// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.ex.util;

import com.intellij.codeWithMe.ClientId;
import com.intellij.diagnostic.Dumpable;
import com.intellij.ide.DataManager;
import com.intellij.ide.actions.DistractionFreeModeController;
import com.intellij.ide.ui.UISettings;
import com.intellij.ide.ui.UISettingsUtils;
import com.intellij.injected.editor.EditorWindow;
import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.ActionPlaces;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.CustomizedDataContext;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.actionSystem.DataSink;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.command.CommandEvent;
import com.intellij.openapi.command.CommandListener;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.diagnostic.AttachmentFactory;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.Caret;
import com.intellij.openapi.editor.CaretAction;
import com.intellij.openapi.editor.CaretActionListener;
import com.intellij.openapi.editor.CaretModel;
import com.intellij.openapi.editor.ComponentInlayRenderer;
import com.intellij.openapi.editor.CustomFoldRegion;
import com.intellij.openapi.editor.CustomWrap;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.EditorBundle;
import com.intellij.openapi.editor.EditorCoreUtil;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.editor.EditorModificationUtilEx;
import com.intellij.openapi.editor.EditorProjection;
import com.intellij.openapi.editor.EditorThreading;
import com.intellij.openapi.editor.FoldRegion;
import com.intellij.openapi.editor.FoldingModel;
import com.intellij.openapi.editor.Inlay;
import com.intellij.openapi.editor.InlayModel;
import com.intellij.openapi.editor.InlayProperties;
import com.intellij.openapi.editor.LogicalPosition;
import com.intellij.openapi.editor.ScrollType;
import com.intellij.openapi.editor.ScrollingModel;
import com.intellij.openapi.editor.SelectionModel;
import com.intellij.openapi.editor.SoftWrap;
import com.intellij.openapi.editor.VisualPosition;
import com.intellij.openapi.editor.colors.EditorColorsManager;
import com.intellij.openapi.editor.colors.EditorColorsScheme;
import com.intellij.openapi.editor.colors.EditorFontType;
import com.intellij.openapi.editor.colors.FontPreferences;
import com.intellij.openapi.editor.colors.TextAttributesKey;
import com.intellij.openapi.editor.event.DocumentListener;
import com.intellij.openapi.editor.event.SelectionEvent;
import com.intellij.openapi.editor.event.SelectionListener;
import com.intellij.openapi.editor.ex.DocumentText;
import com.intellij.openapi.editor.ex.DocumentTextUtil;
import com.intellij.openapi.editor.ex.EditorEx;
import com.intellij.openapi.editor.impl.BreakpointArea;
import com.intellij.openapi.editor.impl.ComplementaryFontsRegistry;
import com.intellij.openapi.editor.impl.EditorImpl;
import com.intellij.openapi.editor.impl.FontInfo;
import com.intellij.openapi.editor.impl.InterLineBreakpointConfiguration;
import com.intellij.openapi.editor.impl.InterLineBreakpointConfigurationProvider;
import com.intellij.openapi.editor.impl.InterLineBreakpointHitArea;
import com.intellij.openapi.editor.impl.Interval;
import com.intellij.openapi.editor.impl.ScrollingModelImpl;
import com.intellij.openapi.editor.impl.TextRangeInterval;
import com.intellij.openapi.editor.impl.view.VisualLinesIterator;
import com.intellij.openapi.editor.markup.TextAttributes;
import com.intellij.openapi.editor.registry.EditorRegistry;
import com.intellij.openapi.editor.textarea.TextComponentEditor;
import com.intellij.openapi.fileEditor.FileEditor;
import com.intellij.openapi.fileEditor.TextEditor;
import com.intellij.openapi.fileEditor.impl.text.TextEditorImpl;
import com.intellij.openapi.fileEditor.impl.text.TextEditorProvider;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.Pair;
import com.intellij.openapi.util.Ref;
import com.intellij.openapi.util.ScalableIcon;
import com.intellij.openapi.util.SystemInfo;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.psi.impl.source.tree.injected.InjectedLanguageEditorUtil;
import com.intellij.ui.ExperimentalUI;
import com.intellij.util.CoroutineScopeKt;
import com.intellij.util.DocumentUtil;
import com.intellij.util.concurrency.ThreadingAssertions;
import com.intellij.util.concurrency.annotations.RequiresEdt;
import com.intellij.util.messages.MessageBusConnection;
import com.intellij.util.ui.JdkConstants;
import com.intellij.util.ui.UIUtil;
import kotlinx.coroutines.CoroutineScope;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.Icon;
import javax.swing.JComponent;
import javax.swing.JPasswordField;
import javax.swing.JScrollBar;
import javax.swing.JViewport;
import javax.swing.event.ChangeEvent;
import javax.swing.event.ChangeListener;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import java.awt.font.FontRenderContext;
import java.util.Arrays;
import java.util.List;
import java.util.function.Supplier;

import static com.intellij.openapi.actionSystem.CommonDataKeys.PROJECT;
import static com.intellij.openapi.editor.impl.InlayModelImpl.showWhenFolded;

public final class EditorUtil {
  private static final Logger LOG = Logger.getInstance(EditorUtil.class);

  private EditorUtil() {
  }

  /**
   * Writes the project of {@code editor} as {@link CommonDataKeys#PROJECT}. A component that writes {@code editor} as
   * {@link CommonDataKeys#EDITOR} calls it, so a data context does not give the editor with the project of another component.
   * An editor without a project or of the default project writes no project.
   */
  @ApiStatus.Internal
  public static void putEditorProject(@NotNull DataSink sink, @NotNull Editor editor) {
    Project project = editor.getProject();
    if (project != null && !project.isDefault()) {
      sink.set(PROJECT, project);
    }
  }

  /**
   * @return true if the editor is in fact an ordinary file editor;
   * false if the editor is part of EditorTextField, CommitMessage etc.
   */
  public static boolean isRealFileEditor(@Nullable Editor editor) {
    return editor != null && TextEditorProvider.getInstance().getTextEditor(editor) instanceof TextEditorImpl;
  }

  public static boolean isPasswordEditor(@Nullable Editor editor) {
    return editor != null && editor.getContentComponent() instanceof JPasswordField;
  }

  public static @Nullable EditorEx getEditorEx(@Nullable FileEditor fileEditor) {
    Editor editor = fileEditor instanceof TextEditor te ? te.getEditor() : null;
    return editor instanceof EditorEx ex ? ex : null;
  }

  public static int getLastVisualLineColumnNumber(@NotNull Editor editor, int line) {
    if (editor instanceof EditorImpl editorImpl) {
      int lineEndOffset = line >= editorImpl.getVisibleLineCount()
                          ? editor.getDocument().getTextLength()
                          : new VisualLinesIterator(editorImpl, line).getVisualLineEndOffset();
      return editor.offsetToVisualPosition(lineEndOffset, true, true).column;
    }
    return EditorThreading.compute(() -> {
      Document document = editor.getDocument();
      int lastLine = document.getLineCount() - 1;
      if (lastLine < 0) {
        return 0;
      }

      // Filter all lines that are not shown because of a collapsed folding region.
      VisualPosition visStart = new VisualPosition(line, 0);
      LogicalPosition logStart = editor.visualToLogicalPosition(visStart);
      int lastLogLine = logStart.line;
      while (lastLogLine < document.getLineCount() - 1) {
        logStart = new LogicalPosition(logStart.line + 1, logStart.column);
        VisualPosition tryVisible = editor.logicalToVisualPosition(logStart);
        if (tryVisible.line != visStart.line) break;
        lastLogLine = logStart.line;
      }

      int resultLogLine = Math.min(lastLogLine, lastLine);
      VisualPosition resVisStart = editor.offsetToVisualPosition(document.getLineStartOffset(resultLogLine));
      VisualPosition resVisEnd = editor.offsetToVisualPosition(document.getLineEndOffset(resultLogLine));

      // Target logical line is not soft wrap affected.
      if (resVisStart.line == resVisEnd.line) {
        return resVisEnd.column;
      }

      int visualLinesToSkip = line - resVisStart.line;
      List<? extends SoftWrap> softWraps = editor.getSoftWrapModel().getSoftWrapsForLine(resultLogLine);
      for (int i = 0; i < softWraps.size(); i++) {
        SoftWrap softWrap = softWraps.get(i);
        CharSequence text = document.getCharsSequence();
        if (visualLinesToSkip <= 0) {
          VisualPosition visual = editor.offsetToVisualPosition(softWrap.getStart() - 1);
          int result = visual.column;
          int x = editor.visualPositionToXY(visual).x;
          // We need to add the width of the next symbol because the current result column points to the last symbol before the soft wrap.
          return result + textWidthInColumns(editor, text, softWrap.getStart() - 1, softWrap.getStart(), x);
        }

        int softWrapLineFeeds = StringUtil.countNewLines(softWrap.getText());
        if (softWrapLineFeeds < visualLinesToSkip) {
          visualLinesToSkip -= softWrapLineFeeds;
          continue;
        }

        // Target visual column is located on the last visual line of the current soft wrap.
        if (softWrapLineFeeds == visualLinesToSkip) {
          if (i >= softWraps.size() - 1) {
            return resVisEnd.column;
          }
          // We need to find visual column for line feed of the next soft wrap.
          SoftWrap nextSoftWrap = softWraps.get(i + 1);
          VisualPosition visual = editor.offsetToVisualPosition(nextSoftWrap.getStart() - 1);
          int result = visual.column;
          int x = editor.visualPositionToXY(visual).x;

          /* We need to add symbol width because current column points to the last symbol before the next soft wrap; */
          result += textWidthInColumns(editor, text, nextSoftWrap.getStart() - 1, nextSoftWrap.getStart(), x);

          int lineFeedIndex = StringUtil.indexOf(nextSoftWrap.getText(), '\n');
          result += textWidthInColumns(editor, nextSoftWrap.getText(), 0, lineFeedIndex, 0);
          return result;
        }

        // Target visual column is the one before line feed introduced by the current soft wrap.
        int softWrapStartOffset = 0;
        int softWrapEndOffset = 0;
        int softWrapTextLength = softWrap.getText().length();
        while (visualLinesToSkip-- > 0) {
          softWrapStartOffset = softWrapEndOffset + 1;
          if (softWrapStartOffset >= softWrapTextLength) {
            assert false;
            return resVisEnd.column;
          }
          softWrapEndOffset = StringUtil.indexOf(softWrap.getText(), '\n', softWrapStartOffset, softWrapTextLength);
          if (softWrapEndOffset < 0) {
            assert false;
            return resVisEnd.column;
          }
        }
        VisualPosition visual = editor.offsetToVisualPosition(softWrap.getStart() - 1);
        int result = visual.column; // Column of the symbol just before the soft wrap
        int x = editor.visualPositionToXY(visual).x;

        // Target visual column is located on the last visual line of the current soft wrap.
        result += textWidthInColumns(editor, text, softWrap.getStart() - 1, softWrap.getStart(), x);
        result += calcColumnNumber(editor, softWrap.getText(), softWrapStartOffset, softWrapEndOffset);
        return result;
      }

      CharSequence editorInfo = "editor's class: " + editor.getClass()
                                + ", all soft wraps: " + editor.getSoftWrapModel().getSoftWrapsForRange(0, document.getTextLength())
                                + ", fold regions: " + Arrays.toString(editor.getFoldingModel().getAllFoldRegions());
      LOG.error("Can't calculate last visual column", new Throwable(), AttachmentFactory.createContext(String.format(
        "Target visual line: %d, mapped logical line: %d, visual lines range for the mapped logical line: [%s]-[%s], soft wraps for "
        + "the target logical line: %s. Editor info: %s",
        line, resultLogLine, resVisStart, resVisEnd, softWraps, editorInfo
      )));

      return resVisEnd.column;
    });
  }

  public static int getVisualLineEndOffset(@NotNull Editor editor, int line) {
    return EditorThreading.compute(() -> {
      VisualPosition endLineVisualPosition = new VisualPosition(line, getLastVisualLineColumnNumber(editor, line));
      return editor.visualPositionToOffset(endLineVisualPosition);
    });
  }

  public static float calcVerticalScrollProportion(@NotNull Editor editor) {
    return EditorThreading.compute(() -> {
      Rectangle viewArea = editor.getScrollingModel().getVisibleAreaOnScrollingFinished();
      if (viewArea.height == 0) {
        return 0f;
      }
      LogicalPosition pos = editor.getCaretModel().getLogicalPosition();
      Point location = editor.logicalPositionToXY(pos);
      return (location.y - viewArea.y) / (float)viewArea.height;
    });
  }

  public static void setVerticalScrollProportion(@NotNull Editor editor, float proportion) {
    EditorThreading.run(() -> {
      Rectangle viewArea = editor.getScrollingModel().getVisibleArea();
      LogicalPosition caretPosition = editor.getCaretModel().getLogicalPosition();
      Point caretLocation = editor.logicalPositionToXY(caretPosition);
      int yPos = caretLocation.y;
      //noinspection lossy-conversions
      yPos -= viewArea.height * proportion;
      editor.getScrollingModel().scrollVertically(yPos);
    });
  }

  public static int calcRelativeCaretPosition(@NotNull Editor editor) {
    return EditorThreading.compute(() -> {
      int caretY = editor.visualLineToY(editor.getCaretModel().getVisualPosition().line);
      int viewAreaPosition = editor.getScrollingModel().getVisibleAreaOnScrollingFinished().y;
      return caretY - viewAreaPosition;
    });
  }

  public static void setRelativeCaretPosition(@NotNull Editor editor, int position) {
    EditorThreading.run(() -> {
      int caretY = editor.visualLineToY(editor.getCaretModel().getVisualPosition().line);
      editor.getScrollingModel().scrollVertically(caretY - position);
    });
  }

  public static void fillVirtualSpaceUntilCaret(@NotNull Editor editor) {
    LogicalPosition position = editor.getCaretModel().getLogicalPosition();
    fillVirtualSpaceUntil(editor, position.column, position.line);
  }

  public static void fillVirtualSpaceUntil(final @NotNull Editor editor, int columnNumber, int lineNumber) {
    int offset = editor.logicalPositionToOffset(new LogicalPosition(lineNumber, columnNumber));
    String filler = EditorModificationUtilEx.calcStringToFillVirtualSpace(editor);
    if (!filler.isEmpty()) {
      WriteAction.run(() -> {
        editor.getDocument().insertString(offset, filler);
        editor.getCaretModel().moveToOffset(offset + filler.length());
      });
    }
  }

  private static int getTabLength(int colNumber, int tabSize) {
    if (tabSize <= 0) {
      tabSize = 1;
    }
    return tabSize - colNumber % tabSize;
  }

  public static int calcColumnNumber(@NotNull Editor editor, @NotNull CharSequence text, int start, int offset) {
    return calcColumnNumber(editor, text, start, offset, getTabSize(editor));
  }

  public static int calcColumnNumber(@Nullable Editor editor,
                                     @NotNull CharSequence text,
                                     int start,
                                     int offset,
                                     int tabSize) {
    if (editor instanceof TextComponentEditor) {
      return offset - start;
    }
    boolean useOptimization = true;
    if (editor != null) {
      SoftWrap softWrap = editor.getSoftWrapModel().getSoftWrap(start);
      useOptimization = softWrap == null;
    }
    if (useOptimization) {
      boolean hasNonTabs = false;
      for (int i = start; i < offset; i++) {
        if (text.charAt(i) == '\t') {
          if (hasNonTabs) {
            useOptimization = false;
            break;
          }
        }
        else {
          hasNonTabs = true;
        }
      }
    }
    if (editor != null && useOptimization) {
      Document document = editor.getDocument();
      if (start < offset - 1 && document.getLineNumber(start) != document.getLineNumber(offset - 1)) {
        String editorInfo = editor instanceof EditorImpl impl ? ". Editor info: " + impl.dumpState() : "";
        String documentInfo;
        if (text instanceof Dumpable dumpable) {
          documentInfo = dumpable.dumpState();
        }
        else {
          documentInfo = "Text holder class: " + text.getClass();
        }
        LOG.error(
          "detected incorrect offset -> column number calculation",
          new Throwable(),
          AttachmentFactory.createContext("start: " + start + ", given offset: " + offset + ", given tab size: " + tabSize + ". " + documentInfo + editorInfo)
        );
      }
    }

    int shift = 0;
    for (int i = start; i < offset; i++) {
      char c = text.charAt(i);
      if (c == '\t') {
        shift += getTabLength(i + shift - start, tabSize) - 1;
      }
    }
    return offset - start + shift;
  }

  public static @NotNull FontInfo fontForChar(char c, @JdkConstants.FontStyle int style, @NotNull Editor editor) {
    return EditorThreading.compute(() -> {
      FontPreferences preferences = editor.getColorsScheme().getFontPreferences();
      FontRenderContext renderContext = FontInfo.getFontRenderContext(editor.getContentComponent());
      return ComplementaryFontsRegistry.getFontAbleToDisplay(c, style, preferences, renderContext);
    });
  }

  public static Icon scaleIconAccordingEditorFont(Icon icon, Editor editor) {
    if (EditorRegistry.current().isGutterIconScaled() && editor instanceof EditorImpl impl && icon instanceof ScalableIcon scalable) {
      float scale = impl.getScale();
      if (Math.abs(1f - scale) > 0.1f) {
        return scalable.scale(scale);
      }
    }
    return icon;
  }

  public static int charWidth(char c, @JdkConstants.FontStyle int fontType, @NotNull Editor editor) {
    return fontForChar(c, fontType, editor).charWidth(c);
  }

  public static int getSpaceWidth(@JdkConstants.FontStyle int fontType, @NotNull Editor editor) {
    int width = charWidth(' ', fontType, editor);
    return width > 0 ? width : 1;
  }

  public static int getPlainSpaceWidth(@NotNull Editor editor) {
    return getSpaceWidth(Font.PLAIN, editor);
  }

  public static int getTabSize(@NotNull Editor editor) {
    return editor.getSettings().getTabSize(editor.getProject());
  }

  public static int nextTabStop(int x, @NotNull Editor editor) {
    int tabSize = getTabSize(editor);
    if (tabSize <= 0) {
      tabSize = 1;
    }
    return nextTabStop(x, editor, tabSize);
  }

  public static int nextTabStop(int x, @NotNull Editor editor, int tabSize) {
    int leftInset = getContentLeftInset(editor);
    return nextTabStop(x - leftInset, getSpaceWidth(Font.PLAIN, editor), tabSize) + leftInset;
  }

  private static int getContentLeftInset(Editor editor) {
    if (editor instanceof EditorImpl editorImpl) {
      return editorImpl.getContentInsets().left;
    }
    return EditorThreading.compute(() -> editor.getContentComponent().getInsets().left);
  }

  public static int nextTabStop(int x, int plainSpaceWidth, int tabSize) {
    if (tabSize <= 0) {
      return x + plainSpaceWidth;
    }
    tabSize *= plainSpaceWidth;
    int nTabs = x / tabSize;
    return (nTabs + 1) * tabSize;
  }

  public static float nextTabStop(float x, float plainSpaceWidth, int tabSize) {
    if (tabSize <= 0) {
      return x + plainSpaceWidth;
    }
    float tabSizePixels = tabSize * plainSpaceWidth;

    int nTabs = (int)((x + plainSpaceWidth / 2) / tabSizePixels);
    return (nTabs + 1) * tabSizePixels;
  }

  public static int textWidthInColumns(@NotNull Editor editor, @NotNull CharSequence text, int start, int end, int x) {
    int startToUse = start;
    int lastTabSymbolIndex = -1;

    // Skip all lines except the last.
    loop:
    for (int i = end - 1; i >= start; i--) {
      switch (text.charAt(i)) {
        case '\n':
          startToUse = i + 1;
          break loop;
        case '\t':
          if (lastTabSymbolIndex < 0) lastTabSymbolIndex = i;
      }
    }

    // Tabulation is assumed to be the only symbol which representation may take various number of visual columns, hence,
    // we return eagerly if no such symbol is found.
    if (lastTabSymbolIndex < 0) {
      return end - startToUse;
    }

    int result = 0;
    int spaceSize = getSpaceWidth(Font.PLAIN, editor);

    // Calculate number of columns up to the latest tabulation symbol.
    for (int i = startToUse; i <= lastTabSymbolIndex; i++) {
      SoftWrap softWrap = editor.getSoftWrapModel().getSoftWrap(i);
      if (softWrap != null) {
        x = softWrap.getIndentInPixels();
      }
      char c = text.charAt(i);
      int prevX = x;
      switch (c) {
        case '\t' -> {
          x = nextTabStop(x, editor);
          result += columnsNumber(x - prevX, spaceSize);
        }
        case '\n' -> x = result = 0;
        default -> {
          x += charWidth(c, Font.PLAIN, editor);
          result++;
        }
      }
    }

    // Add remaining tabulation-free columns.
    result += end - lastTabSymbolIndex - 1;
    return result;
  }

  /**
   * Allows to answer how many visual columns are occupied by the given width.
   *
   * @param width          target width
   * @param plainSpaceSize width of the single space symbol within the target editor (in plain font style)
   * @return number of visual columns are occupied by the given width
   */
  public static int columnsNumber(int width, int plainSpaceSize) {
    int result = width / plainSpaceSize;
    if (width % plainSpaceSize > 0) {
      result++;
    }
    return result;
  }

  public static int columnsNumber(float width, float plainSpaceSize) {
    return (int)Math.ceil(width / plainSpaceSize);
  }

  /**
   * Allows to answer what width in pixels is required to draw fragment of the given char array from {@code [start; end)} interval
   * at the given editor.
   * <p/>
   * Tabulation symbols are processed specially, i.e. it's ta
   * <p/>
   * <b>Note:</b> it's assumed that target text fragment remains to the single line, i.e. line feed symbols within it are not
   * treated specially.
   *
   * @param editor   editor that will be used for target text representation
   * @param text     target text holder
   * @param start    offset within the given char array that points to target text start (inclusive)
   * @param end      offset within the given char array that points to target text end (exclusive)
   * @param fontType font type to use for target text representation
   * @param x        {@code 'x'} coordinate that should be used as a starting point for target text representation.
   *                 It's necessity is implied by the fact that IDEA editor may represent tabulation symbols in any range
   *                 from {@code [1; tab size]} (check {@link #nextTabStop(int, Editor)} for more details)
   * @return width in pixels required for target text representation
   */
  public static int textWidth(@NotNull Editor editor,
                              @NotNull CharSequence text,
                              int start,
                              int end,
                              @JdkConstants.FontStyle int fontType,
                              int x) {
    int result = 0;
    for (int i = start; i < end; i++) {
      char c = text.charAt(i);
      if (c != '\t') {
        FontInfo font = fontForChar(c, fontType, editor);
        result += font.charWidth(c);
        continue;
      }

      result += nextTabStop(x + result, editor) - result - x;
    }
    return result;
  }

  /**
   * Calculates the text range of the line under the current caret.
   * Note: it's neither visual, nor logical line; refer to {@link #calcSurroundingRange} for more info.
   */
  public static @NotNull TextRange calcCaretLineTextRange(@NotNull Editor editor) {
    return logicalPairToTextRange(editor, calcCaretLineRange(editor));
  }

  /**
   * Calculates the boundaries of the line under the current caret.
   * Note: it's neither visual, nor logical line; refer to {@link #calcSurroundingRange} for more info.
   */
  public static @NotNull Pair<LogicalPosition, LogicalPosition> calcCaretLineRange(@NotNull Editor editor) {
    VisualPosition caretPosition = editor.getCaretModel().getCurrentCaret().getVisualPosition();
    return calcSurroundingRange(editor, caretPosition, caretPosition);
  }

  /**
   * Calculates the text range of the line under the specified caret.
   * Note: it's neither visual, nor logical line; refer to {@link #calcSurroundingRange} for more info.
   */
  public static @NotNull TextRange calcCaretLineTextRange(@NotNull Caret caret) {
    return logicalPairToTextRange(caret.getEditor(), calcCaretLineRange(caret));
  }

  /**
   * Calculates the boundaries of the line under the specified caret.
   * Note: it's neither visual, nor logical line; refer to {@link #calcSurroundingRange} for more info.
   */
  public static @NotNull Pair<LogicalPosition, LogicalPosition> calcCaretLineRange(@NotNull Caret caret) {
    VisualPosition caretPosition = caret.getVisualPosition();
    return calcSurroundingRange(caret.getEditor(), caretPosition, caretPosition);
  }

  public static @NotNull TextRange calcSurroundingTextRange(@NotNull Editor editor,
                                                            @NotNull VisualPosition start,
                                                            @NotNull VisualPosition end) {
    return logicalPairToTextRange(editor, calcSurroundingRange(editor, start, end));
  }

  /**
   * Calculates the range covering line(s) between the specified visual positions.
   * The "line" in question is neither visual, nor logical; it rather has traits of both:
   * <ul>
   *   <li>the "line" may span across several logical lines if there are folded regions;</li>
   *   <li>the "line" may also span across several soft-wrapped visual lines.</li>
   * </ul>
   * <p>
   * Ultimately, this is the most intuitive definition of a line for user-facing actions
   * like "Duplicate Line", "Extend Line Selection", and Copy/Cut with no selection.
   *
   * <p>
   * Here's a more strict definition: this method calculates logical positions
   * that surround the given visual positions and conform to the following criteria:
   * <ul>
   *   <li>located at the start or the end of the visual line;</li>
   *   <li>doesn't have soft wrap at the target offset;</li>
   * </ul>
   * <p>
   * Here's an example of a line that would be covered in its entirety
   * (the very first and the very last positions are returned here):
   * <pre>
   *
   *   first line [soft-wrap->
   *     ->] some [start]text[end] [fold-start]fold line 1
   *                                           fold line 2
   *                                           fold line 3[fold-end] [soft-wrap->
   *     ->] end text
   * </pre>
   *
   * @return pair of the closest surrounding non-soft-wrapped logical positions for the visual line start and end
   * @see #getNotFoldedLineStartOffset(Editor, int)
   * @see #getNotFoldedLineEndOffset(Editor, int)
   */
  @SuppressWarnings("AssignmentToForLoopParameter")
  public static @NotNull Pair<LogicalPosition, LogicalPosition> calcSurroundingRange(@NotNull Editor editor,
                                                                                     @NotNull VisualPosition start,
                                                                                     @NotNull VisualPosition end) {
    return EditorThreading.compute(() -> {
      final Document document = editor.getDocument();
      final FoldingModel foldingModel = editor.getFoldingModel();

      LogicalPosition first = editor.visualToLogicalPosition(new VisualPosition(start.line, 0));
      for (
        int line = first.line, offset = document.getLineStartOffset(line);
        offset >= 0;
        offset = document.getLineStartOffset(line)) {
        final FoldRegion foldRegion = foldingModel.getCollapsedRegionAtOffset(offset);
        if (foldRegion == null) {
          first = new LogicalPosition(line, 0);
          break;
        }
        final int foldEndLine = document.getLineNumber(foldRegion.getStartOffset());
        if (foldEndLine <= line) {
          first = new LogicalPosition(line, 0);
          break;
        }
        line = foldEndLine;
      }


      LogicalPosition second = editor.visualToLogicalPosition(new VisualPosition(end.line, 0));
      for (
        int line = second.line, offset = document.getLineEndOffset(line);
        offset <= document.getTextLength();
        offset = document.getLineEndOffset(line)) {
        final FoldRegion foldRegion = foldingModel.getCollapsedRegionAtOffset(offset);
        if (foldRegion == null) {
          second = new LogicalPosition(line + 1, 0);
          break;
        }
        final int foldEndLine = document.getLineNumber(foldRegion.getEndOffset());
        if (foldEndLine <= line) {
          second = new LogicalPosition(line + 1, 0);
          break;
        }
        line = foldEndLine;
      }

      if (second.line >= document.getLineCount()) {
        second = editor.offsetToLogicalPosition(document.getTextLength());
      }
      return Pair.create(first, second);
    });
  }

  private static @NotNull TextRange logicalPairToTextRange(@NotNull Editor editor,
                                                           @NotNull Pair<LogicalPosition, LogicalPosition> logicalPair) {
    return TextRange.create(editor.logicalPositionToOffset(logicalPair.first),
                            editor.logicalPositionToOffset(logicalPair.second));
  }

  /**
   * Finds the start offset of visual line at which given offset is located, not taking soft wraps into account.
   */
  public static int getNotFoldedLineStartOffset(@NotNull Editor editor, int offset) {
    return getNotFoldedLineStartOffset(editor, offset, false);
  }

  public static int getNotFoldedLineStartOffset(@NotNull Editor editor, int startOffset, boolean stopAtInvisibleFoldRegions) {
    return EditorThreading.compute(() -> getNotFoldedLineStartOffset(editor.getDocument(), editor.getFoldingModel(), startOffset, stopAtInvisibleFoldRegions));
  }

  @ApiStatus.Internal
  public static int getNotFoldedLineStartOffset(@NotNull Document document, @NotNull FoldingModel foldingModel, int startOffset, boolean stopAtInvisibleFoldRegions) {
    int offset = startOffset;
    while (true) {
      offset = DocumentUtil.getLineStartOffset(offset, document);
      FoldRegion foldRegion = foldingModel.getCollapsedRegionAtOffset(offset - 1);
      if (foldRegion == null ||
          stopAtInvisibleFoldRegions && foldRegion.getPlaceholderText().isEmpty() ||
          foldRegion.getStartOffset() >= offset) {
        break;
      }
      offset = foldRegion.getStartOffset();
    }
    return offset;
  }

  @ApiStatus.Internal
  public static int getNotFoldedLineStartOffset(@NotNull DocumentText document, @NotNull FoldingModel foldingModel, int startOffset, boolean stopAtInvisibleFoldRegions) {
    int offset = startOffset;
    while (true) {
      offset = DocumentTextUtil.getLineStartOffsetAt(document, offset);
      FoldRegion foldRegion = foldingModel.getCollapsedRegionAtOffset(offset - 1);
      if (foldRegion == null ||
          stopAtInvisibleFoldRegions && foldRegion.getPlaceholderText().isEmpty() ||
          foldRegion.getStartOffset() >= offset) {
        break;
      }
      offset = foldRegion.getStartOffset();
    }
    return offset;
  }

  /**
   * Finds the end offset of visual line at which given offset is located, not taking soft wraps into account.
   */
  public static int getNotFoldedLineEndOffset(@NotNull Editor editor, int offset) {
    return getNotFoldedLineEndOffset(editor, offset, false);
  }

  public static int getNotFoldedLineEndOffset(@NotNull Editor editor, int startOffset, boolean stopAtInvisibleFoldRegions) {
    return EditorThreading.compute(() -> getNotFoldedLineEndOffset(editor.getDocument(), editor.getFoldingModel(), startOffset, stopAtInvisibleFoldRegions));
  }

  @ApiStatus.Internal
  public static int getNotFoldedLineEndOffset(@NotNull Document document, @NotNull FoldingModel foldingModel, int startOffset, boolean stopAtInvisibleFoldRegions) {
    int offset = startOffset;
    while (true) {
      offset = getLineEndOffset(offset, document);
      FoldRegion foldRegion = foldingModel.getCollapsedRegionAtOffset(offset);
      if (foldRegion == null ||
          stopAtInvisibleFoldRegions && foldRegion.getPlaceholderText().isEmpty() ||
          foldRegion.getEndOffset() <= offset) {
        break;
      }
      offset = foldRegion.getEndOffset();
    }
    return offset;
  }

  @ApiStatus.Internal
  public static int getNotFoldedLineEndOffset(@NotNull DocumentText document, @NotNull FoldingModel foldingModel, int startOffset, boolean stopAtInvisibleFoldRegions) {
    int offset = startOffset;
    while (true) {
      offset = DocumentTextUtil.getLineEndOffsetAt(document, offset);
      FoldRegion foldRegion = foldingModel.getCollapsedRegionAtOffset(offset);
      if (foldRegion == null ||
          stopAtInvisibleFoldRegions && foldRegion.getPlaceholderText().isEmpty() ||
          foldRegion.getEndOffset() <= offset) {
        break;
      }
      offset = foldRegion.getEndOffset();
    }
    return offset;
  }

  private static int getLineEndOffset(int offset, Document document) {
    if (offset >= document.getTextLength()) {
      return offset;
    }
    int lineNumber = document.getLineNumber(offset);
    return document.getLineEndOffset(lineNumber);
  }

  public static void scrollToTheEnd(@NotNull Editor editor) {
    scrollToTheEnd(editor, false);
  }

  public static void scrollToTheEnd(@NotNull Editor editor, boolean preferVerticalScroll) {
    editor.getSelectionModel().removeSelection();
    Document document = editor.getDocument();
    int lastLine = Math.max(0, document.getLineCount() - 1);
    boolean caretWasAtLastLine = editor.getCaretModel().getLogicalPosition().line == lastLine;
    editor.getCaretModel().moveToOffset(document.getTextLength());
    ScrollingModel scrollingModel = editor.getScrollingModel();
    if (preferVerticalScroll && document.getLineStartOffset(lastLine) == document.getLineEndOffset(lastLine)) {
      // don't move 'focus' to empty last line
      int scrollOffset;
      if (editor instanceof EditorEx ex) {
        JScrollBar verticalScrollBar = ex.getScrollPane().getVerticalScrollBar();
        scrollOffset = verticalScrollBar.getMaximum() - verticalScrollBar.getModel().getExtent();
      }
      else {
        scrollOffset = editor.getContentComponent().getHeight() - scrollingModel.getVisibleArea().height;
      }
      scrollingModel.scrollVertically(scrollOffset);
    }
    else if (!caretWasAtLastLine) {
      // don't scroll to the end of the last line (IDEA-124688)...
      scrollingModel.scrollTo(new LogicalPosition(lastLine, 0), ScrollType.RELATIVE);
    }
    else {
      // ...unless the caret was already on the last line - then scroll to the end of it.
      scrollingModel.scrollToCaret(ScrollType.RELATIVE);
    }
  }

  public static boolean isChangeFontSize(@NotNull MouseWheelEvent e) {
    if (e.getWheelRotation() == 0) return false;
    return SystemInfo.isMac
           ? !e.isControlDown() && e.isMetaDown() && !e.isAltDown() && !e.isShiftDown()
           : e.isControlDown() && !e.isMetaDown() && !e.isAltDown() && !e.isShiftDown();
  }

  public static boolean isCaretInVirtualSpace(@NotNull Editor editor) {
    return inVirtualSpace(editor, editor.getCaretModel().getLogicalPosition());
  }

  public static boolean inVirtualSpace(@NotNull Editor editor, @NotNull LogicalPosition logicalPosition) {
    return EditorCoreUtil.inVirtualSpace(editor, logicalPosition);
  }

  public static void reinitSettings() {
    EditorFactory.getInstance().refreshAllEditors();
  }

  public static @NotNull TextRange getSelectionInAnyMode(Editor editor) {
    return EditorThreading.compute(() -> {
      List<Caret> carets = editor.getCaretModel().getAllCarets();
      return carets.getFirst().getSelectionRange().union(carets.getLast().getSelectionRange());
    });
  }

  public static int logicalToVisualLine(@NotNull Editor editor, int logicalLine) {
    return EditorThreading.compute(() -> {
      LogicalPosition logicalPosition = new LogicalPosition(logicalLine, 0);
      VisualPosition visualPosition = editor.logicalToVisualPosition(logicalPosition);
      return visualPosition.line;
    });
  }

  /**
   * First value returned is the range of {@code y} coordinates in editor coordinate space (relative to
   * {@code editor.getContentComponent()}), corresponding to a given logical line in a document. Most often, a logical line corresponds to a
   * single visual line, in that case the returned range has a height of {@code editor.getLineHeight()} (or a height of fold region
   * placeholder, if the line is collapsed in a {@link CustomFoldRegion}). This will be not the case, if the
   * line is soft-wrapped. Then the vertical range will be larger, as it will include several visual lines. Block inlays displayed on
   * either side of the calculated range, are not included in the result.
   * <p>
   * The second value is a sub-range no other logical line maps to (or {@code null} if there's no such sub-range).
   *
   * @return EXCLUSIVE intervals [startY, endY)
   * @see #yToLogicalLineRange(Editor, int)
   */
  public static @NotNull Pair<@NotNull Interval, @Nullable Interval> logicalLineToYRange(@NotNull Editor editor, int logicalLine) {
    if (logicalLine < 0) throw new IllegalArgumentException("Logical line is negative: " + logicalLine);
    return EditorThreading.compute(() -> {
      Document document = editor.getDocument();
      int startVisualLine;
      int endVisualLine;
      boolean topOverlapped;
      boolean bottomOverlapped;
      if (logicalLine >= document.getLineCount()) {
        startVisualLine = endVisualLine = logicalToVisualLine(editor, logicalLine);
        topOverlapped = bottomOverlapped = false;
      }
      else {
        int lineStartOffset = document.getLineStartOffset(logicalLine);
        int lineEndOffset = document.getLineEndOffset(logicalLine);
        FoldRegion foldRegion = editor.getFoldingModel().getCollapsedRegionAtOffset(lineStartOffset);
        if (foldRegion instanceof CustomFoldRegion customFold) {
          int startY = editor.visualLineToY(editor.offsetToVisualLine(foldRegion.getStartOffset(), false));
          Interval interval = new TextRangeInterval(startY, startY + customFold.getHeightInPixels());
          return Pair.create(interval, foldRegion.getStartOffset() == document.getLineStartOffset(logicalLine) &&
                                       foldRegion.getEndOffset() == document.getLineEndOffset(logicalLine) ? interval : null);
        }
        startVisualLine = editor.offsetToVisualLine(lineStartOffset, false);
        endVisualLine = startVisualLine + editor.getSoftWrapModel().getSoftWrapsForRange(lineStartOffset + 1, lineEndOffset - 1).size();
        topOverlapped = editor.getFoldingModel().isOffsetCollapsed(lineStartOffset - 1);
        bottomOverlapped = logicalLine + 1 < document.getLineCount() &&
                           editor.getFoldingModel().isOffsetCollapsed(document.getLineStartOffset(logicalLine + 1) - 1);
      }
      int[] startRange = editor.visualLineToYRange(startVisualLine);
      int[] endRange = endVisualLine == startVisualLine ? startRange : editor.visualLineToYRange(endVisualLine);
      int startY = startRange[0];
      int endY = endRange[1];
      int startYEx = topOverlapped ? startRange[1] : startY;
      int endYEx = bottomOverlapped ? endRange[0] : endY;
      return Pair.create(new TextRangeInterval(startY, endY), startYEx < endYEx ? new TextRangeInterval(startYEx, endYEx) : null);
    });
  }

  /**
   * Returns the range of logical lines corresponding to a given {@code y} coordinate in editor coordinate space (relative to
   * {@code editor.getContentComponent()}), with both ends of the interval inclusive. Most often, a given {@code y} coordinate corresponds
   * to only one logical line. This might be not the case due to the presence of folded regions in editor. In that case, all logical lines
   * corresponding to the visual line will be returned.
   *
   * @return INCLUSIVE interval [startLogicalLine, endLogicalLine]
   * @see #logicalLineToYRange(Editor, int)
   */
  public static @NotNull Interval yToLogicalLineRange(@NotNull Editor editor, int y) {
    return EditorThreading.compute(() -> {
      int visualLine = editor.yToVisualLine(y);
      if (editor instanceof EditorImpl impl) {
        VisualLinesIterator iterator = new VisualLinesIterator(impl, visualLine);
        if (!iterator.atEnd()) {
          return new TextRangeInterval(iterator.getStartLogicalLine(), iterator.getEndLogicalLine());
        }
      }
      int startLogicalLine = editor.visualToLogicalPosition(new VisualPosition(visualLine, 0, false)).line;
      int endLogicalLine = editor.visualToLogicalPosition(new VisualPosition(visualLine, Integer.MAX_VALUE, true)).line;
      return new TextRangeInterval(startLogicalLine, endLogicalLine);
    });
  }

  public static int yPositionToLogicalLine(@NotNull Editor editor, @NotNull MouseEvent event) {
    return yPositionToLogicalLine(editor, event.getY());
  }

  public static int yPositionToLogicalLine(@NotNull Editor editor, @NotNull Point point) {
    return yPositionToLogicalLine(editor, point.y);
  }

  public static int yPositionToLogicalLine(@NotNull Editor editor, int y) {
    return EditorThreading.compute(() -> {
      int line = editor instanceof EditorImpl ? editor.yToVisualLine(y) : y / editor.getLineHeight();
      return editor.visualToLogicalPosition(new VisualPosition(line, 0)).line;
    });
  }

  /**
   * Maps {@code y} to a logical line in editor (in the same way as {@link #yPositionToLogicalLine(Editor, int)} does), except that for
   * coordinates, corresponding to block inlay or custom fold region locations, {@code -1} is returned.
   */
  public static int yToLogicalLineNoCustomRenderers(@NotNull Editor editor, int y) {
    return EditorThreading.compute(() -> {
      int visualLine = editor.yToVisualLine(y);
      int[] yRange = editor.visualLineToYRange(visualLine);
      if (y < yRange[0] || y >= yRange[1]) return -1;
      return visualToLogicalLine(editor, visualLine);
    });
  }

  private static int visualToLogicalLine(@NotNull Editor editor, int visualLine) {
    int line = editor.visualToLogicalPosition(new VisualPosition(visualLine, 0)).line;
    Document document = editor.getDocument();
    if (line < document.getLineCount()) {
      int lineStartOffset = document.getLineStartOffset(line);
      FoldRegion foldRegion = editor.getFoldingModel().getCollapsedRegionAtOffset(lineStartOffset);
      if (foldRegion instanceof CustomFoldRegion) {
        return -1;
      }
    }
    return line;
  }

  @ApiStatus.Internal
  public static @NotNull BreakpointArea yToLogicalLineWithInterLineDetection(@NotNull Editor editor, @NotNull MouseEvent event) {
    int y = event.getY();
    if (!(editor instanceof EditorImpl editorImpl)) {
      int logicalLine = yToLogicalLineNoCustomRenderers(editor, y);
      if (logicalLine < 0) {
        return BreakpointArea.INVALID;
      }
      return new BreakpointArea.OnLine(logicalLine);
    }

    return EditorThreading.compute(() -> {
      int visualLine = editor.yToVisualLine(y);
      int visualLineStartY = editor.visualLineToY(visualLine);
      int logicalLine = visualToLogicalLine(editor, visualLine);
      int lineHeight = editor.getLineHeight();

      if (logicalLine < 0) {
        return BreakpointArea.INVALID;
      }

      int lineNumberMiddle = visualLineStartY + lineHeight / 2;
      boolean hitAboveLineNumber = y < lineNumberMiddle;
      int documentLineCount = editor.getDocument().getLineCount();
      int nextLogicalLine = logicalLine + (hitAboveLineNumber ? 0 : 1);
      int configurationLine = !hitAboveLineNumber && nextLogicalLine >= documentLineCount ? logicalLine : nextLogicalLine;

      InterLineBreakpointConfiguration configuration =
        InterLineBreakpointConfigurationProvider.findConfigurationForLine(editor, configurationLine);
      if (configuration == null) {
        // no interline configuration -- proceed with the standard logic
        int[] yRange = editor.visualLineToYRange(visualLine);
        if (y < yRange[0] || y >= yRange[1]) {
          return BreakpointArea.INVALID;
        }
        return new BreakpointArea.OnLine(logicalLine);
      }

      int nextVisualLine = editor.yToVisualLine(y + lineHeight);
      int shift = calculateInterLineShift(editorImpl, visualLine, nextVisualLine);
      // as animator expands the vertical space between the lines,
      // we can increase the hit area as well
      int padding = configuration.getHitArea() == InterLineBreakpointHitArea.MEDIUM
                    ? shift
                    : 2 * shift;
      // make sure that top+bottom padding doesn't exceed half of the line height
      // (i.e., inter-line hits don't take more space than on-line hits)
      int totalPadding = Math.min(padding, lineHeight / 4);

      BreakpointArea.CursorSuggestion cursorSuggestion;
      if (y >= visualLineStartY + totalPadding && y <= visualLineStartY + lineHeight - totalPadding) {
        cursorSuggestion = BreakpointArea.CursorSuggestion.ON_LINE;
      }
      else {
        cursorSuggestion = hitAboveLineNumber ? BreakpointArea.CursorSuggestion.ABOVE_LINE : BreakpointArea.CursorSuggestion.BELOW_LINE;
      }

      return BreakpointArea.from(
        logicalLine,
        nextLogicalLine,
        documentLineCount,
        event.getModifiersEx(),
        cursorSuggestion,
        configuration
      );
    });
  }

  public static boolean isAtLineEnd(@NotNull Editor editor, int offset) {
    return EditorThreading.compute(() -> {
      Document document = editor.getDocument();
      if (offset < 0 || offset > document.getTextLength()) {
        return false;
      }
      int line = document.getLineNumber(offset);
      return offset == document.getLineEndOffset(line);
    });
  }

  /**
   * Setting selection using {@link SelectionModel#setSelection(int, int)} or {@link Caret#setSelection(int, int)} methods can result
   * in resulting selection range to be larger than requested (in case requested range intersects with collapsed fold regions).
   * This method will make sure interfering collapsed regions are expanded first, so that resulting selection range is exactly as
   * requested.
   */
  public static void setSelectionExpandingFoldedRegionsIfNeeded(@NotNull Editor editor, int startOffset, int endOffset) {
    EditorThreading.run(() -> {
      FoldingModel foldingModel = editor.getFoldingModel();
      FoldRegion startFoldRegion = foldingModel.getCollapsedRegionAtOffset(startOffset);
      if (startFoldRegion != null && (startFoldRegion.getStartOffset() == startOffset || startFoldRegion.isExpanded())) {
        startFoldRegion = null;
      }
      FoldRegion endFoldRegion = foldingModel.getCollapsedRegionAtOffset(endOffset);
      if (endFoldRegion != null && (endFoldRegion.getStartOffset() == endOffset || endFoldRegion.isExpanded())) {
        endFoldRegion = null;
      }
      if (startFoldRegion != null || endFoldRegion != null) {
        final FoldRegion finalStartFoldRegion = startFoldRegion;
        final FoldRegion finalEndFoldRegion = endFoldRegion;
        foldingModel.runBatchFoldingOperation(() -> {
          if (finalStartFoldRegion != null) finalStartFoldRegion.setExpanded(true);
          if (finalEndFoldRegion != null) finalEndFoldRegion.setExpanded(true);
        });
      }
      editor.getSelectionModel().setSelection(startOffset, endOffset);
    });
  }

  /**
   * This returns a {@link Font#PLAIN} font from family, used in editor, with size matching editor font size (except in
   * presentation mode, when adjusted presentation mode font size is used). Returned font has fallback variants (i.e. if main font doesn't
   * support certain Unicode characters, some other font may be used to display them), but fallback mechanism differs from the one used in
   * editor.
   * <p/>
   * <b>Note:</b> it's not a font used in the exact instance of {@link Editor},
   * because of presentation mode adjustment and because of per-editor font size scaling.
   */
  public static Font getEditorFont() {
    return EditorThreading.compute(() -> {
      float fontSize = UISettingsUtils.getInstance().getScaledEditorFontSize();
      if (UISettings.getInstance().getPresentationMode()) {
        fontSize -= 4f;
      }

      EditorColorsScheme scheme = EditorColorsManager.getInstance().getGlobalScheme();
      Font editorFont = scheme.getFont(EditorFontType.PLAIN);
      if (editorFont.getSize() != fontSize) {
        editorFont = editorFont.deriveFont(fontSize);
      }
      return UIUtil.getFontWithFallback(editorFont);
    });
  }

  public static @NotNull Font getEditorFont(int size) {
    return EditorThreading.compute(() -> {
      EditorColorsScheme scheme = EditorColorsManager.getInstance().getGlobalScheme();
      Font font = scheme.getFont(EditorFontType.PLAIN).deriveFont((float)size);
      return UIUtil.getFontWithFallback(font);
    });
  }

  public static int getDefaultCaretWidth() {
    return EditorRegistry.current().caretWidth();
  }

  /**
   * Number of virtual soft wrap introduced lines on a current logical line before the visual position that corresponds
   * to the current logical position.
   */
  public static int getSoftWrapCountAfterLineStart(@NotNull Editor editor, @NotNull LogicalPosition position) {
    return EditorThreading.compute(() -> {
      int startOffset = editor.getDocument().getLineStartOffset(position.line);
      int endOffset = editor.logicalPositionToOffset(position);
      return editor.getSoftWrapModel().getSoftWrapsForRange(startOffset, endOffset).size();
    });
  }

  /**
   * Whether the attributes can change the font or the foreground color of the text.
   * The font style and the font families change the font.
   */
  public static boolean attributesImpactFontStyleOrColor(@Nullable TextAttributes attributes) {
    return attributesImpactFontStyle(attributes) || attributesImpactForegroundColor(attributes);
  }

  /**
   * Whether the attributes can change the font of the text: its font style, its font families or its font size in em.
   */
  public static boolean attributesImpactFontStyle(@Nullable TextAttributes attributes) {
    return attributes == TextAttributes.ERASE_MARKER ||
           (attributes != null &&
            (attributes.getFontType() != Font.PLAIN || attributes.getFontFamilies() != null || attributes.getFontSizeEm() != null));
  }

  public static boolean attributesImpactForegroundColor(@Nullable TextAttributes attributes) {
    return attributes == TextAttributes.ERASE_MARKER || (attributes != null && attributes.getForegroundColor() != null);
  }

  public static boolean isCurrentCaretPrimary(@NotNull Editor editor) {
    return editor.getCaretModel().getCurrentCaret() == editor.getCaretModel().getPrimaryCaret();
  }

  public static void disposeWithEditor(@NotNull Editor editor, @NotNull Disposable disposable) {
    EditorThreading.run(() -> {
      if (editor.isDisposed()) {
        Disposer.dispose(disposable);
        return;
      }
      // for injected editors disposal will happen only when host editor is disposed,
      // but this seems to be the best we can do (there are no notifications on disposal of injected editor)
      Editor hostEditor = InjectedLanguageEditorUtil.getTopLevelEditor(editor);
      // a projection lives as long as the editor that shows its document
      if (hostEditor instanceof EditorProjection projection) {
        hostEditor = projection.getHostEditor();
      }
      if (hostEditor instanceof EditorImpl editorImpl) {
        //noinspection deprecation
        if (!Disposer.tryRegister(editorImpl.getDisposable(), disposable)) {
          Disposer.dispose(disposable);
        }
      }
      else {
        LOG.warn("Cannot watch for disposal of " + editor);
      }
    });
  }

  public static void runBatchFoldingOperationOutsideOfBulkUpdate(@NotNull Editor editor, @NotNull Runnable operation) {
    if (editor.getDocument().isInBulkUpdate()) {
      Disposable disposable = Disposer.newDisposable();
      editor.getDocument().addDocumentListener(new DocumentListener() {
        @Override
        public void bulkUpdateFinished(@NotNull Document document) {
          Disposer.dispose(disposable);
          editor.getFoldingModel().runBatchFoldingOperation(operation);
        }
      }, disposable);
      disposeWithEditor(editor, disposable);
    }
    else {
      editor.getFoldingModel().runBatchFoldingOperation(operation);
    }
  }

  public static void runWithAnimationDisabled(@NotNull Editor editor, @NotNull Runnable taskWithScrolling) {
    ScrollingModel scrollingModel = editor.getScrollingModel();
    if (!(scrollingModel instanceof ScrollingModelImpl scrollingImpl)) {
      taskWithScrolling.run();
    }
    else {
      boolean animationWasEnabled = scrollingImpl.isAnimationEnabled();
      scrollingModel.disableAnimation();
      try {
        taskWithScrolling.run();
      }
      finally {
        if (animationWasEnabled) scrollingModel.enableAnimation();
      }
    }
  }

  public static @NotNull String displayCharInEditor(char c, @NotNull TextAttributesKey textAttributesKey, @NotNull String fallback) {
    EditorColorsScheme scheme = EditorColorsManager.getInstance().getGlobalScheme();
    TextAttributes textAttributes = scheme.getAttributes(textAttributesKey);
    int style = textAttributes != null ? textAttributes.getFontType() : Font.PLAIN;
    FontInfo fallbackFont = ComplementaryFontsRegistry.getFontAbleToDisplay(c, style, scheme.getFontPreferences(), null);
    return fallbackFont.canDisplay(c) ? String.valueOf(c) : fallback;
  }

  /**
   * Performs inlay-aware conversion of offset to visual position in editor. If there are inlays at given position, their
   * 'related to preceding text' property will be taken account to determine resulting position. Specifically, resulting position will
   * match caret's visual position if it's moved to the given offset using {@link Caret#moveToOffset(int)} call.
   * <p>
   * NOTE: if editor is an {@link EditorWindow}, corresponding offset is treated as an offset in injected editor, but returned position
   * is always related to host editor.
   *
   * @see InlayProperties#relatesToPrecedingText(boolean)
   */
  public static @NotNull VisualPosition inlayAwareOffsetToVisualPosition(@NotNull Editor editor, int offset) {
    return EditorThreading.compute(() -> {
      Editor e = editor;
      LogicalPosition logicalPosition = e.offsetToLogicalPosition(offset);
      if (e instanceof EditorWindow window) {
        logicalPosition = window.injectedToHost(logicalPosition);
        e = window.getDelegate();
      }
      VisualPosition pos = e.logicalToVisualPosition(logicalPosition);
      Inlay<?> inlay;
      while ((inlay = e.getInlayModel().getInlineElementAt(pos)) != null) {
        if (inlay.isRelatedToPrecedingText()) break;
        pos = new VisualPosition(pos.line, pos.column + 1);
      }
      return pos;
    });
  }

  public static int getTotalInlaysHeight(@NotNull List<? extends Inlay<?>> inlays) {
    int sum = 0;
    for (Inlay<?> inlay : inlays) {
      sum += inlay.getHeightInPixels();
    }
    return sum;
  }

  public static int getInlaysHeight(@NotNull Editor editor, int visualLine, boolean above) {
    return getInlaysHeight(editor.getInlayModel(), visualLine, above);
  }

  @ApiStatus.Internal
  public static int getInlaysHeight(@NotNull InlayModel inlayModel, int visualLine, boolean above) {
    return getTotalInlaysHeight(inlayModel.getBlockElementsForVisualLine(visualLine, above));
  }

  /**
   * Tells whether given inlay element is invisible due to folding of text in editor
   */
  public static boolean isInlayFolded(@NotNull Inlay<?> inlay) {
    if (showWhenFolded(inlay)) {
      return false;
    }
    return EditorThreading.compute(() -> {
      Editor editor = inlay.getEditor();
      Inlay.Placement placement = inlay.getPlacement();
      int offset = inlay.getOffset();
      if (placement == Inlay.Placement.AFTER_LINE_END) {
        offset = DocumentUtil.getLineEndOffset(offset, editor.getDocument());
      }
      else if ((placement == Inlay.Placement.ABOVE_LINE || placement == Inlay.Placement.BELOW_LINE) && !inlay.isRelatedToPrecedingText()) {
        offset--;
      }
      FoldingModel foldingModel = editor.getFoldingModel();
      return foldingModel.isOffsetCollapsed(offset) ||
             ((placement == Inlay.Placement.INLINE || placement == Inlay.Placement.AFTER_LINE_END) &&
              foldingModel.getCollapsedRegionAtOffset(offset - 1) instanceof CustomFoldRegion);
    });
  }

  /**
   * Returns top Y coordinate of editor visual line's area. The latter includes visual line itself and block inlays related to it.
   */
  public static int getVisualLineAreaStartY(@NotNull Editor editor, int visualLine) {
    return EditorThreading.compute(() -> editor.visualLineToYRange(visualLine)[0] - getInlaysHeight(editor, visualLine, true));
  }

  /**
   * Returns bottom Y coordinate of editor visual line's area. The latter includes visual line itself and block inlays related to it.
   * @noinspection unused
   */
  public static int getVisualLineAreaEndY(@NotNull Editor editor, int visualLine) {
    return EditorThreading.compute(() -> editor.visualLineToYRange(visualLine)[1] + getInlaysHeight(editor, visualLine, false));
  }

  /**
   * This is similar to {@link SelectionModel#addSelectionListener(SelectionListener, Disposable)}, but when selection changes happen within
   * the scope of {@link CaretModel#runForEachCaret(CaretAction)} call, there will be only one notification at the end of iteration over
   * carets.
   */
  public static void addBulkSelectionListener(@NotNull Editor editor, @NotNull SelectionListener listener, @NotNull Disposable disposable) {
    Ref<Pair<int[], int[]>> selectionBeforeBulkChange = new Ref<>();
    Ref<Boolean> selectionChangedDuringBulkChange = new Ref<>();
    editor.getSelectionModel().addSelectionListener(new SelectionListener() {
      @Override
      public void selectionChanged(@NotNull SelectionEvent e) {
        if (selectionBeforeBulkChange.isNull()) {
          listener.selectionChanged(e);
        }
        else {
          selectionChangedDuringBulkChange.set(Boolean.TRUE);
        }
      }
    }, disposable);
    editor.getCaretModel().addCaretActionListener(new CaretActionListener() {
      @Override
      public void beforeAllCaretsAction() {
        selectionBeforeBulkChange.set(getSelectionOffsets());
        selectionChangedDuringBulkChange.set(null);
      }

      @Override
      public void afterAllCaretsAction() {
        if (!selectionChangedDuringBulkChange.isNull()) {
          Pair<int[], int[]> beforeBulk = selectionBeforeBulkChange.get();
          Pair<int[], int[]> afterBulk = getSelectionOffsets();
          listener.selectionChanged(new SelectionEvent(editor, beforeBulk.first, beforeBulk.second, afterBulk.first, afterBulk.second));
        }
        selectionBeforeBulkChange.set(null);
      }

      private Pair<int[], int[]> getSelectionOffsets() {
        return Pair.create(editor.getSelectionModel().getBlockSelectionStarts(), editor.getSelectionModel().getBlockSelectionEnds());
      }
    }, disposable);
  }

  /**
   * If a command is currently executing (see {@link CommandProcessor}), schedules the execution of given task before the end of that
   * command (so that it becomes part of it), otherwise does nothing.
   */
  public static void performBeforeCommandEnd(@NotNull Runnable task) {
    if (!CommandProcessor.getInstance().isCommandInProgress()) return;
    MessageBusConnection connection = ApplicationManager.getApplication().getMessageBus().connect();
    connection.subscribe(CommandListener.TOPIC, new CommandListener() {
      @Override
      public void beforeCommandFinished(@NotNull CommandEvent event) {
        task.run();
      }

      @Override
      public void commandFinished(@NotNull CommandEvent event) {
        connection.disconnect();
      }
    });
  }

  public static boolean isPrimaryCaretVisible(@NotNull Editor editor) {
    return EditorThreading.compute(() -> {
      Rectangle visibleArea = editor.getScrollingModel().getVisibleArea();
      Caret caret = editor.getCaretModel().getPrimaryCaret();
      Point caretPoint = editor.visualPositionToXY(caret.getVisualPosition());
      return visibleArea.contains(caretPoint);
    });
  }

  /**
   * Virtual space (after line end, and after end of text), inlays and space between visual lines (where block inlays are located),
   * as well as custom fold regions, are excluded.
   */
  public static boolean isPointOverText(@NotNull Editor editor, @NotNull Point point) {
    return EditorThreading.compute(() -> {
      VisualPosition visualPosition = editor.xyToVisualPosition(point);
      int[] yRange = editor.visualLineToYRange(visualPosition.line);
      if (point.y < yRange[0] || point.y >= yRange[1]) return false; // block inlay space
      if (editor.getSoftWrapModel().isInsideOrBeforeSoftWrap(visualPosition)) return false; // soft wrap
      LogicalPosition logicalPosition = editor.visualToLogicalPosition(visualPosition);
      int offset = editor.logicalPositionToOffset(logicalPosition);
      if (editor.getFoldingModel().getCollapsedRegionAtOffset(offset) instanceof CustomFoldRegion) return false;
      if (!logicalPosition.equals(editor.offsetToLogicalPosition(offset))) return false; // virtual space
      List<Inlay<?>> inlays = editor.getInlayModel().getInlineElementsInRange(offset, offset);
      if (!inlays.isEmpty()) {
        List<CustomWrap> customWraps = editor.getCustomWrapModel().getWrapsAtOffset(offset);
        VisualPosition inlaysStart = editor.offsetToVisualPosition(offset, false, false);
        if (customWraps.isEmpty()) {
          if (inlaysStart.line == visualPosition.line) {
            int relX = point.x - editor.visualPositionToXY(inlaysStart).x;
            if (relX >= 0 && relX < inlays.stream().mapToInt(i -> i.getWidthInPixels()).sum()) return false; // inline inlay
          }
        }
        else {
          if (inlaysStart.line == visualPosition.line) {
            int relX = point.x - editor.visualPositionToXY(inlaysStart).x;
            if (relX >= 0 && relX < inlays.stream().filter(i -> !i.isRelatedToPrecedingText()).mapToInt(i -> i.getWidthInPixels()).sum()) {
              return false; // inline inlay after custom wrap
            }
          }
          else if (inlaysStart.line - 1 == visualPosition.line) {
            inlaysStart = editor.offsetToVisualPosition(offset, false, true);
            int relX = point.x - editor.visualPositionToXY(inlaysStart).x;
            if (relX >= 0 && relX < inlays.stream().filter(i -> i.isRelatedToPrecedingText()).mapToInt(i -> i.getWidthInPixels()).sum()) {
              return false; // inline inlay before custom wrap
            }
          }
        }
      }
      return true;
    });
  }

  /**
   * Shows notification about maximum number of carets reached in editor.
   */
  public static void notifyMaxCarets(@NotNull Editor editor) {
    Long lastTimeStamp = editor.getUserData(EditorNotification.LAST_MAX_CARETS_NOTIFY_TIMESTAMP);
    long currentTimeStamp = System.currentTimeMillis();
    if (lastTimeStamp != null && (currentTimeStamp - lastTimeStamp) < EditorNotification.MAX_CARETS_NOTIFY_INTERVAL_MS) return;
    editor.putUserData(EditorNotification.LAST_MAX_CARETS_NOTIFY_TIMESTAMP, currentTimeStamp);
    NotificationGroupManager.getInstance().getNotificationGroup("too.many.carets")
      .createNotification(
        EditorBundle.message("editor.max.carets.hint", editor.getCaretModel().getMaxCaretCount()),
        NotificationType.INFORMATION)
      .notify(editor.getProject());
  }

  /**
   * Tells whether maximum allowed number of carets is reached in editor. If it's the case, notification is shown
   */
  public static boolean checkMaxCarets(@NotNull Editor editor) {
    return EditorThreading.compute(() -> {
      CaretModel caretModel = editor.getCaretModel();
      if (caretModel.getCaretCount() >= caretModel.getMaxCaretCount()) {
        notifyMaxCarets(editor);
        return true;
      }
      return false;
    });
  }

  public static boolean isCaretInsideSelection(@Nullable Caret caret) {
    return EditorThreading.compute(() -> caret != null &&
           caret.hasSelection() &&
           caret.getOffset() >= caret.getSelectionStart() &&
           caret.getOffset() <= caret.getSelectionEnd());
  }

  public static boolean contextMenuInvokedOutsideOfSelection(@NotNull AnActionEvent e) {
    return EditorThreading.compute(() -> {
      if (!ActionPlaces.EDITOR_POPUP.equals(e.getPlace())) return false;
      Editor editor = e.getData(CommonDataKeys.EDITOR);
      return editor != null && editor.getSelectionModel().hasSelection() &&
             !isCaretInsideSelection(e.getData(CommonDataKeys.CARET));
    });
  }

  public static @NotNull DataContext getEditorDataContext(@NotNull Editor editor) {
    DataContext context = DataManager.getInstance().getDataContext(editor.getContentComponent());
    if (PROJECT.getData(context) == editor.getProject()) {
      return context;
    }
    return CustomizedDataContext.withSnapshot(context, sink -> {
      Project project = editor.getProject();
      if (project != null) sink.set(PROJECT, project);
      else sink.setNull(PROJECT);
    });
  }

  private static final class EditorNotification {
    private static final Key<Long> LAST_MAX_CARETS_NOTIFY_TIMESTAMP = Key.create("last.max.carets.notify.timestamp");
    private static final long MAX_CARETS_NOTIFY_INTERVAL_MS = 10_000;
  }

  public static boolean isBreakPointsOnLineNumbers() {
    return UISettings.getInstance().getShowBreakpointsOverLineNumbers()
           && ExperimentalUI.isNewUI()
           && !UISettings.getInstance().getPresentationMode()
           && !DistractionFreeModeController.isDistractionFreeModeEnabled();
  }

  public static boolean isBlockLikeCaret(final @NotNull Caret caret) {
    return switch (caret.getVisualAttributes().getShape()) {
      case DEFAULT -> caret.getEditor().isInsertMode() == caret.getEditor().getSettings().isBlockCursor();
      case BLOCK, BOX, UNDERSCORE -> true;
      case BAR -> caret.getVisualAttributes().getThickness() > 0.5f;
    };
  }

  @ApiStatus.Internal
  @RequiresEdt
  public static void runWhenViewportReady(@NotNull EditorEx editor, @NotNull Runnable scrollLambda) {
    runWhenViewportReady(editor, scrollLambda, () -> {
      Disposable disposable = Disposer.newDisposable();
      disposeWithEditor(editor, disposable);
      return disposable;
    });
  }

  @ApiStatus.Internal
  @RequiresEdt
  public static void runWhenViewportReady(
    @NotNull EditorEx editor,
    @NotNull CoroutineScope awaitingScope,
    @NotNull Runnable scrollLambda
  ) {
    runWhenViewportReady(editor, scrollLambda, () -> CoroutineScopeKt.asDisposable(awaitingScope));
  }

  /**
   * Calculates the target shift amount for inter-line expansion.
   * Returns 0 if no shift is needed (e.g., there's already enough space from block inlays).
   *
   * @return the shift amount in pixels, or 0 if no shift is needed
   */
  @ApiStatus.Internal
  public static int calculateInterLineShift(EditorImpl editor, int visualLineAbove, int visualLineBelow) {
    int lineHeight = editor.getLineHeight();
    if (visualLineAbove < 0 && visualLineBelow < 0) {
      return 0;
    }

    int extraSpace = 0;
    if (visualLineBelow >= 0) {
      VisualLinesIterator iterator = new VisualLinesIterator(editor, visualLineBelow);
      if (!iterator.atEnd()) {
        for (Inlay<?> inlay : iterator.getBlockInlaysAbove()) {
          extraSpace += inlay.getHeightInPixels();
        }
      }
    }

    if (extraSpace >= lineHeight * 1.5) {
      return 0;
    }

    return (lineHeight - editor.getAscent()) / 2;
  }

  @ApiStatus.Internal
  public static void scrollToInlay(@NotNull Editor editor, @NotNull Inlay<? extends ComponentInlayRenderer<JComponent>> inlay) {
    Rectangle bounds = inlay.getBounds();
    if (ClientId.isCurrentlyUnderLocalId() && bounds != null) {
      ScrollingModel scrollingModel = editor.getScrollingModel();
      scrollingModel.scrollVertically(bounds.y);
    }
    else {
      ComponentInlayRenderer<JComponent> renderer = inlay.getRenderer();
      JComponent component = renderer.getComponent();
      Dimension componentSize = component.getSize();
      component.scrollRectToVisible(new Rectangle(componentSize));
    }
  }

  private static void runWhenViewportReady(
    @NotNull EditorEx editor,
    @NotNull Runnable scrollLambda,
    @NotNull Supplier<Disposable> lazyDisposable
  ) {
    ThreadingAssertions.assertEventDispatchThread();
    JViewport viewport = editor.getScrollPane().getViewport();
    if (isReady(viewport)) {
      scrollLambda.run();
    } else {
      Disposable disposable = lazyDisposable.get();
      ViewportReadyAwaiter awaiter = new ViewportReadyAwaiter(editor.getComponent(), viewport, scrollLambda);
      Disposer.register(disposable, awaiter);
    }
  }

  private static boolean isReady(@NotNull JViewport viewport) {
    if (!viewport.isShowing()) {
      return false;
    }
    Dimension extentSize = viewport.getExtentSize();
    return extentSize.getWidth() != 0 && extentSize.getHeight() != 0;
  }

  private record ViewportReadyAwaiter(
    JComponent editorComponent,
    JViewport viewport,
    Runnable onReady
  ) implements ChangeListener, Disposable  {

    ViewportReadyAwaiter {
      viewport.addChangeListener(this);
    }

    @Override
    public void stateChanged(ChangeEvent e) {
      if (isReady(viewport)) {
        Disposer.dispose(this);
        editorComponent.validate(); // ensure scrollbar is ready. Otherwise, incorrect scrolling may occur
        onReady.run();
      }
    }

    @Override
    public void dispose() {
      viewport.removeChangeListener(this);
    }
  }
}

// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.diagnostic.Attachment;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.event.DocumentEvent;
import com.intellij.openapi.editor.ex.DocumentText;
import com.intellij.openapi.editor.impl.EditorImpl;
import com.intellij.util.text.CharArrayUtil;
import it.unimi.dsi.fastutil.objects.ObjectLinkedOpenHashSet;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.text.Bidi;
import java.util.function.Consumer;

/**
 * Editor text layout storage. Layout is stored on a per-logical-line basis,
 * it's created lazily (when requested) and invalidated on document changes or when explicitly requested.
 * The cache describes the document text of the view snapshot. The view gives it each document change, see {@link #applyDocumentChange}.
 *
 * @see DocumentLineLayout
 */
final class TextLayoutCache implements Disposable {
  private static final Logger LOG = Logger.getInstance(TextLayoutCache.class);

  private static final int MAX_CHUNKS_IN_ACTIVE_EDITOR = 1000;
  private static final int MAX_CHUNKS_IN_INACTIVE_EDITOR = 10;

  private final EditorView myView;
  private final ComponentVisibilityTracker myVisibilityTracker;
  private final boolean myStickyLayout; // the cache keeps the layouts of the sticky lines panel, see the constructor
  /**
   * What the cache knows about each line, see {@link DocumentLineState}, or null after the disposal.
   */
  private DocumentLineStates myLines;

  /**
   * The text that {@link #myLines} describes. The states have the line count of this text.
   */
  private DocumentText myDocumentText;

  private final ObjectLinkedOpenHashSet<LineChunk> laidOutChunks = new ObjectLinkedOpenHashSet<>(MAX_CHUNKS_IN_ACTIVE_EDITOR);

  /**
   * Says that the cache reported a view snapshot of another document text since the last change of its own text.
   */
  private boolean myDocumentMismatchReported;

  /**
   * The text layout inputs of the layouts that the cache holds, or null before the first chunk layout after a reset.
   */
  private @Nullable TextLayoutInputs layoutInputs;
  private final Consumer<LineChunk> removeLaidOutChunk = laidOutChunks::remove;

  /**
   * Creates an empty cache of {@code document}, the document text of the view snapshot.
   * With {@code sticky}, the cache keeps the layouts of the sticky lines panel, see {@link LineChunk#layOut}.
   * They do not describe the lines of the editor, so the size manager does not hear about them.
   * Such a cache keeps only the lines that it knows something about, see {@link DocumentLineStates.Sparse}.
   */
  TextLayoutCache(
    EditorView view,
    @NotNull DocumentText document,
    ComponentVisibilityTracker visibilityTracker,
    boolean sticky
  ) {
    myView = view;
    myVisibilityTracker = visibilityTracker;
    myStickyLayout = sticky;
    myDocumentText = document;
    myLines = sticky
              ? new DocumentLineStates.Sparse(document.lineCount())
              : new DocumentLineStates.Dense(document.lineCount());
    myVisibilityTracker.runWhenHidden(this, this::trimChunkCache);
  }

  /**
   * Returns the layout of a logical line.
   * A line without a layout gets a new layout of the document text of {@code viewSnapshot}.
   * The cache must describe that document text. Otherwise the method returns a layout that the cache does not keep for the line.
   * It reports the first such call after each change of the cache text.
   * A snapshot with the text layout values must have the inputs of the cached layouts, see {@link #checkLayoutInputs}.
   */
  @NotNull DocumentLineLayout getLineLayout(@NotNull EditorViewSnapshot viewSnapshot, int line) {
    checkDisposed();
    if (viewSnapshot.document() != myDocumentText) {
      reportDocumentMismatch();
      return newLineLayout(viewSnapshot, line, false);
    }
    if (viewSnapshot.hasTextLayoutValues()) {
      checkLayoutInputs(viewSnapshot.textLayoutInputs());
    }
    if (line >= myLines.lineCount()) {
      LOG.error(
        "Unexpected cache state",
        new Attachment("editorState.txt", myView.getEditor().dumpState())
      );
    }
    return switch (myLines.get(line)) {
      case DocumentLineLayout cached -> cached;
      case DocumentLineState.LeftToRightText _ -> createLineLayout(viewSnapshot, line, true);
      case null -> createLineLayout(viewSnapshot, line, false);
    };
  }

  private @NotNull DocumentLineLayout createLineLayout(
    @NotNull EditorViewSnapshot viewSnapshot,
    int line,
    boolean skipBidiLayout
  ) {
    DocumentLineLayout layout = newLineLayout(viewSnapshot, line, skipBidiLayout);
    myLines.set(line, layout);
    return layout;
  }

  boolean hasCachedLayoutFor(int line) {
    return getCachedLineLayout(line) != null;
  }

  /**
   * Returns the layout of the line when the cache has one, and creates no layout.
   * Returns null for a line outside the cache, and after the disposal.
   */
  @Nullable DocumentLineLayout getCachedLineLayout(int line) {
    if (myLines == null || line < 0 || line >= myLines.lineCount()) {
      return null;
    }
    return switch (myLines.get(line)) {
      case DocumentLineLayout layout -> layout;
      case DocumentLineState.LeftToRightText _ -> null;
      case null -> null;
    };
  }

  /**
   * Returns the fragments of {@code chunk} of the logical line {@code line} in logical order.
   * A chunk without fragments gets a new layout of the document text of {@code viewSnapshot}, see {@link LineChunk#layOut}.
   * The snapshot must have metrics and a font resolver, see {@link EditorView#getSnapshotForTextLayout}.
   * The array never changes, so the caller can keep reading it after the cache drops the layout of the chunk.
   * The caller must not write to it.
   * The call counts as a use of the chunk. Over its chunk limit, the cache drops the fragments of the least recently used chunk.
   * A cache of the sticky lines panel lays out the chunk as a sticky layout, see the constructor.
   */
  LineFragment[] ensureLayout(
    LineChunk chunk,
    EditorViewSnapshot viewSnapshot,
    int line,
    byte level
  ) {
    LineFragment[] known = chunk.getFragments();
    onChunkAccess(chunk);
    if (known != null) {
      return known;
    }
    return layOut(
      chunk,
      viewSnapshot,
      line,
      level
    );
  }

  /**
   * Makes {@code inputs} the text layout inputs of the layouts that the cache holds.
   * A change of an input must reset the cache first, see {@link #reset}.
   * Other values than the earlier inputs show a missed reset. The cache then drops all its layouts and reports the change,
   * so a missed reset gives new layouts and not wrong ones.
   */
  void checkLayoutInputs(@NotNull TextLayoutInputs inputs) {
    TextLayoutInputs previousInputs = layoutInputs;
    String mismatch = previousInputs == null || previousInputs == inputs ? null : previousInputs.findMismatch(inputs);
    if (mismatch == null) {
      layoutInputs = inputs;
      return;
    }
    reset(myDocumentText);
    layoutInputs = inputs;
    EditorView.reportContractViolation(
      "The text layout inputs changed without a reset of the text layout cache: " + mismatch,
      new Attachment("editorState.txt", myView.getEditor().dumpState())
    );
  }

  void invalidateLines(int startLine, int endLine) {
    invalidateLines(startLine, endLine, endLine, false);
  }

  /**
   * Drops the layouts of all lines, and what the cache knows about the bidi text of each line.
   * The cache then describes {@code document}, the document text of the view snapshot.
   * The next layout of a line analyzes its text again.
   */
  void reset(@NotNull DocumentText document) {
    checkDisposed();
    layoutInputs = null;
    myDocumentText = document;
    myDocumentMismatchReported = false;
    invalidateLines(0, myLines.lineCount() - 1, document.lineCount() - 1, true);
    if (myLines.lineCount() != document.lineCount()) {
      LOG.error(
        "Error resetting text layout cache",
        new Attachment("editorState.txt", myView.getEditor().dumpState())
      );
    }
  }

  /**
   * Drops the layouts of the lines that {@code event} changes in {@code oldDocument}, which becomes {@code newDocument}.
   * The cache must describe {@code oldDocument}. Otherwise it logs an error and resets itself to {@code newDocument}.
   * A disposed cache ignores the change.
   */
  void applyDocumentChange(
    @NotNull DocumentText oldDocument,
    @NotNull DocumentText newDocument,
    @NotNull DocumentEvent event
  ) {
    if (myLines == null) {
      return;
    }
    if (oldDocument != myDocumentText) {
      LOG.error(
        "Text layout cache missed a document change before " + event,
        new Attachment("editorState.txt", myView.getEditor().dumpState())
      );
      reset(newDocument);
      return;
    }
    int oldEndLine = getAdjustedLineNumber(oldDocument, event.getOffset() + event.getOldLength());
    int newEndLine = getAdjustedLineNumber(newDocument, event.getOffset() + event.getNewLength());
    int startLine = newDocument.lineNumber(event.getOffset());
    boolean bidiRequired = !isLeftToRight(stateOf(startLine)) ||
                           !isLeftToRight(stateOf(oldEndLine)) ||
                           isBidiLayoutRequired(event.getNewFragment());
    myDocumentText = newDocument;
    myDocumentMismatchReported = false;
    invalidateLines(startLine, oldEndLine, newEndLine, bidiRequired);
    if (myLines.lineCount() != newDocument.lineCount()) {
      LOG.error(
        "Error updating text layout cache after " + event,
        new Attachment("editorState.txt", myView.getEditor().dumpState())
      );
      reset(newDocument);
    }
  }

  @Override
  public void dispose() {
    myLines = null;
    laidOutChunks.clear();
    layoutInputs = null;
  }

  private int getChunkCacheSizeLimit() {
    return myVisibilityTracker.isShowing()
           ? MAX_CHUNKS_IN_ACTIVE_EDITOR
           : MAX_CHUNKS_IN_INACTIVE_EDITOR;
  }

  /**
   * Drops the layouts of the lines from {@code startLine} to {@code oldEndLine}, which become the lines to {@code newEndLine}.
   * A line that the cache knew as left-to-right stays known as such, unless {@code dropLeftToRightStates} is true.
   */
  private void invalidateLines(int startLine, int oldEndLine, int newEndLine, boolean dropLeftToRightStates) {
    checkDisposed();
    int endLine = Math.min(oldEndLine, newEndLine);
    myLines.replaceAll(startLine, endLine, state -> {
      removeChunksFromCache(state);
      boolean leftToRight = !dropLeftToRightStates && isLeftToRight(state);
      return leftToRight ? DocumentLineState.LEFT_TO_RIGHT_TEXT : null;
    });
    myLines.moveLinesAfter(oldEndLine, newEndLine, this::removeChunksFromCache);
  }

  /**
   * Returns the state of the line, or null for a line outside the cache and after the disposal.
   */
  private @Nullable DocumentLineState stateOf(int line) {
    return myLines != null && line >= 0 && line < myLines.lineCount() ? myLines.get(line) : null;
  }

  private void removeChunksFromCache(@Nullable DocumentLineState state) {
    switch (state) {
      case DocumentLineLayout layout -> layout.forEachChunk(removeLaidOutChunk);
      case DocumentLineState.LeftToRightText _ -> {
      }
      case null -> {
      }
    }
  }

  /**
   * Says whether the cache knows that the text of the line needs no bidi analysis. A line without a state is not known.
   */
  private static boolean isLeftToRight(@Nullable DocumentLineState state) {
    return switch (state) {
      case DocumentLineLayout layout -> layout.isLtr();
      case DocumentLineState.LeftToRightText _ -> true;
      case null -> false;
    };
  }

  /**
   * Creates the layout of the logical line {@code line} of the document text of {@code viewSnapshot}.
   * The editor hears about a line that needs bidi runs.
   */
  private DocumentLineLayout newLineLayout(
    EditorViewSnapshot viewSnapshot,
    int line,
    boolean skipBidiLayout
  ) {
    DocumentLineLayout layout = DocumentLineLayout.create(viewSnapshot, line, skipBidiLayout);
    if (layout.hasBidiText()) {
      myView.getEditor().bidiTextFound();
    }
    return layout;
  }

  /**
   * Lays out {@code chunk} of the logical line {@code line}, keeps the layout in the chunk, and passes on what the layout found.
   * The editor resolves the font keys that the layout met unresolved. The size manager hears about a new layout of an editor line.
   */
  private LineFragment[] layOut(
    LineChunk chunk,
    EditorViewSnapshot viewSnapshot,
    int line,
    byte level
  ) {
    EditorImpl editor = myView.getEditor();
    DocumentText document = viewSnapshot.document();
    int lineStartOffset = document.lineStartOffset(line);
    int start = lineStartOffset + chunk.getStartOffset();
    int end = lineStartOffset + chunk.getEndOffset();
    if (LOG.isDebugEnabled()) {
      LOG.debug("Text layout for " + editor.getVirtualFile() + " (" + start + "-" + end + ")");
    }
    IterationState.FontSources fontSources = IterationState.FontSources.of(editor);
    LineChunk.Layout layout = LineChunk.layOut(
      fontSources,
      viewSnapshot,
      start,
      end,
      level,
      myStickyLayout,
      chunk.getTextClass()
    );
    chunk.keepLayout(layout);
    for (TextFontsKey key : layout.unresolvedKeys()) {
      editor.recordUnresolvedTextFonts(key, start, end);
    }
    if (!myStickyLayout) {
      myView.getSizeManager().textLayoutPerformed(document, start, end);
    }
    return layout.fragments();
  }

  private void onChunkAccess(@NotNull LineChunk chunk) {
    if (laidOutChunks.addAndMoveToFirst(chunk) && laidOutChunks.size() > getChunkCacheSizeLimit()) {
      debug();
      laidOutChunks.removeLast().clearFragments();
    }
  }

  private void trimChunkCache() {
    int limit = getChunkCacheSizeLimit();
    while (laidOutChunks.size() > limit) {
      debug();
      laidOutChunks.removeLast().clearFragments();
    }
  }

  private void debug() {
    if (LOG.isDebugEnabled()) {
      LOG.debug("Clearing chunk for " + myView.getEditor().getVirtualFile());
    }
  }

  private static int getAdjustedLineNumber(@NotNull DocumentText document, int offset) {
    return document.length() == 0 ? -1 : document.lineNumber(offset);
  }

  private void reportDocumentMismatch() {
    if (myDocumentMismatchReported) {
      return;
    }
    myDocumentMismatchReported = true;
    EditorView.reportContractViolation(
      "The text layout cache describes another document text than the view snapshot",
      new Attachment("editorState.txt", myView.getEditor().dumpState())
    );
  }

  private void checkDisposed() {
    if (myLines == null) {
      myView.getEditor().throwDisposalError("Editor is already disposed");
    }
  }

  private static boolean isBidiLayoutRequired(@NotNull CharSequence text) {
    char[] chars = CharArrayUtil.fromSequence(text);
    return Bidi.requiresBidi(chars, 0, chars.length);
  }
}

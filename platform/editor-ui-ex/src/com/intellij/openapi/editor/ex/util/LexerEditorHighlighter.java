// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.ex.util;

import com.intellij.lexer.FlexAdapter;
import com.intellij.lexer.Lexer;
import com.intellij.lexer.RestartableLexer;
import com.intellij.lexer.TokenIterator;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.diagnostic.Attachment;
import com.intellij.openapi.diagnostic.ExceptionWithAttachments;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.colors.EditorColorsScheme;
import com.intellij.openapi.editor.colors.TextAttributesKey;
import com.intellij.openapi.editor.elf.ElfFeatureFlag;
import com.intellij.openapi.editor.event.DocumentEvent;
import com.intellij.openapi.editor.ex.PrioritizedDocumentListener;
import com.intellij.openapi.editor.highlighter.EditorHighlighter;
import com.intellij.openapi.editor.highlighter.HighlighterClient;
import com.intellij.openapi.editor.highlighter.HighlighterIterator;
import com.intellij.openapi.editor.impl.EditorDocumentPriorities;
import com.intellij.openapi.editor.markup.TextAttributes;
import com.intellij.openapi.fileTypes.PlainSyntaxHighlighter;
import com.intellij.openapi.fileTypes.SyntaxHighlighter;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Comparing;
import com.intellij.openapi.util.Pair;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.util.text.Strings;
import com.intellij.psi.tree.IElementType;
import com.intellij.util.text.ImmutableCharSequence;
import com.intellij.util.text.SingleCharSequence;
import com.intellij.util.ui.UIUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicReferenceFieldUpdater;
import java.util.function.UnaryOperator;

import static com.intellij.diagnostic.ControlFlowExceptionsKt.rethrowControlFlowException;

public class LexerEditorHighlighter implements EditorHighlighter, PrioritizedDocumentListener {

  /**
   * Receives the tokens of {@link #setText}. An implementation overrides one of the two {@code addToken} methods.
   * The highlighter calls the {@code long} form when the class of the processor overrides it.
   * Otherwise it calls the deprecated {@code int} form with the legacy view of the datum, see {@link DataStorage#toLegacyData},
   * and logs one warning for the class of the processor.
   * The platform processors override both forms, so a processor that wraps one of them can forward either form.
   */
  protected interface TokenProcessor {
    default void addToken(
      int tokenIndex,
      int startOffset,
      int endOffset,
      long data,
      @NotNull IElementType tokenType
    ) {
      throw new UnsupportedOperationException(getClass().getName() + " does not override addToken with a long datum");
    }

    /**
     * @deprecated The {@code int} datum cannot hold a token index above 65 535 and a full lexer state.
     * Override {@link #addToken(int, int, int, long, IElementType)}.
     */
    @Deprecated
    default void addToken(
      int tokenIndex,
      int startOffset,
      int endOffset,
      int data,
      @NotNull IElementType tokenType
    ) {
      throw new UnsupportedOperationException(getClass().getName() + " does not override addToken");
    }

    default void finish() {
    }
  }

  private static final Logger LOG = Logger.getInstance(LexerEditorHighlighter.class);
  private static final ClassValue<Boolean> ADDS_LONG_DATA = new ClassValue<>() {
    @Override
    protected Boolean computeValue(@NotNull Class<?> type) {
      try {
        // getMethod also finds an override in an interface default method, which a walk over the superclasses misses.
        boolean addsLongData = type.getMethod("addToken", int.class, int.class, int.class, long.class, IElementType.class)
                                 .getDeclaringClass() != TokenProcessor.class;
        if (!addsLongData) {
          LOG.warn(type.getName() + " overrides only the deprecated int form of TokenProcessor.addToken. " +
                   "The int datum keeps 16 bits of the lexer state and has no restartable flag, " +
                   "so an incremental update can restart the lexer where it cannot restart. Override the long form.");
        }
        return addsLongData;
      }
      catch (NoSuchMethodException e) {
        throw new AssertionError(e);
      }
    }
  };

  /**
   * Tells whether the class of {@code processor} overrides the {@code long} form of {@code addToken}.
   */
  static boolean addsLongData(@NotNull TokenProcessor processor) {
    return ADDS_LONG_DATA.get(processor.getClass());
  }

  private static final int LEXER_INCREMENTALITY_THRESHOLD = 200;
  private static final Set<Class<?>> NON_INCREMENTAL_LEXERS = new HashSet<>();
  private static final AtomicReferenceFieldUpdater<LexerEditorHighlighter, AttributesState> ATTRIBUTES_STATE_UPDATER =
    AtomicReferenceFieldUpdater.newUpdater(LexerEditorHighlighter.class, AttributesState.class, "myAttributesState");

  private final Lexer myLexer;
  private final SyntaxHighlighter myHighlighter;
  private final int myInitialState;
  private HighlighterClient myEditor;
  private SegmentArrayWithData mySegments;
  /**
   * The segment index that the last {@link #createIterator} found. It only makes the next search faster. Guarded by {@code this}.
   */
  private int myLastFoundSegmentIndex;
  private volatile AttributesState myAttributesState;
  private CharSequence myText;

  public LexerEditorHighlighter(@NotNull SyntaxHighlighter highlighter, @NotNull EditorColorsScheme scheme) {
    myAttributesState = new AttributesState(scheme, TokenTypeTable.empty(), TokenTypeTable.empty());
    myLexer = highlighter.getHighlightingLexer();
    myLexer.start(Strings.EMPTY_CHAR_SEQUENCE);
    myInitialState = myLexer.getState();
    myHighlighter = highlighter;
    mySegments = createSegments();
  }

  public HighlighterClient getClient() {
    return myEditor;
  }

  public @NotNull SegmentArrayWithData getSegments() {
    return mySegments;
  }

  public @NotNull EditorColorsScheme getScheme() {
    return myAttributesState.scheme();
  }

  public @NotNull SyntaxHighlighter getSyntaxHighlighter() {
    return myHighlighter;
  }

  public boolean isPlain() {
    return myHighlighter instanceof PlainSyntaxHighlighter;
  }

  public final synchronized boolean checkContentIsEqualTo(@NotNull CharSequence sequence) {
    Document document = getDocument();
    return document != null &&
           isInSyncWithDocument() &&
           Comparing.equal(document.getImmutableCharSequence(), sequence);
  }

  public boolean isValid() {
    Project project = myEditor.getProject();
    return project != null && !project.isDisposed();
  }

  public synchronized @NotNull List<TextAttributes> getAttributesForPreviousAndTypedChars(
    @NotNull Document document,
    int offset,
    char c
  ) {
    CharSequence text = document.getImmutableCharSequence();
    CharSequence newText = StringUtil.replaceSubSequence(text, offset, offset, new SingleCharSequence(c));
    List<IElementType> tokenTypes = getTokenType(newText, offset);
    TextAttributes a1 = getAttributes(tokenTypes.get(0)).clone();
    TextAttributes a2 = getAttributes(tokenTypes.get(1)).clone();
    return Arrays.asList(a1, a2);
  }

  @Override
  public void setEditor(@NotNull HighlighterClient editor) {
    LOG.assertTrue(myEditor == null, "Highlighters cannot be reused with different editors");
    myEditor = editor;
  }

  @Override
  public void setColorScheme(@NotNull EditorColorsScheme scheme) {
    updateAttributesState(state -> state.withScheme(scheme));
  }

  @Override
  public @NotNull HighlighterIterator createIterator(int startOffset) {
    synchronized (this) {
      if (!isInSyncWithDocument()) {
        Document document = getDocument();
        assert document != null;
        if (document.isInBulkUpdate()) {
          document.setInBulkUpdate(false); // bulk mode failed
        }
        doSetText(document.getImmutableCharSequence());
      }
      try {
        int latestValidOffset = mySegments.getLastValidOffset();
        return new HighlighterIteratorImpl(Math.clamp(startOffset, 0, latestValidOffset));
      } catch (CancellationException e) {
        throw e;
      } catch (Throwable t) {
        rethrowControlFlowException(t);
        LOG.error("Error creating highlighter iterator at offset " + startOffset + " in " + this, t);
        return new EmptyEditorHighlighter().createIterator(startOffset);
      }
    }
  }

  @Override
  public synchronized void documentChanged(@NotNull DocumentEvent e) {
    try {
      Document document = e.getDocument();
      if (document.isInBulkUpdate()) {
        myText = null;
        mySegments.removeAll();
        return;
      }
      incrementalUpdate(e.getOffset(), e.getOldLength(), e.getNewLength(), document);
    } catch (ProcessCanceledException ex) {
      myText = null;
      mySegments.removeAll();
      throw ex;
    } catch (RuntimeException ex) {
      throw new InvalidStateException(this, "Error updating  after " + e, ex);
    }
  }

  @Override
  public int getPriority() {
    return EditorDocumentPriorities.LEXER_EDITOR;
  }

  @Override
  public void setText(@NotNull CharSequence text) {
    synchronized (this) {
      doSetText(text);
    }
  }

  /**
   * Defines how to pack/unpack and store highlighting states.
   * <p>
   * By default an editor highlighter uses {@link StatefulTokenStorage} for a {@link RestartableLexer} and {@link PlainTokenStorage}
   * for every other lexer. Both storages keep the index of the token type ({@link IElementType#getRegistryIndex()}) and restore
   * the type from the element type registry with {@link IElementType#find(int)}.
   * {@link StatefulTokenStorage} also keeps the full lexer state.
   * <p>
   * If you need to store more information during syntax highlighting or
   * if your element types cannot be restored from {@link IElementType#getRegistryIndex()},
   * you can implement you own storage and override this method.
   * <p>
   * As an example, see {@link org.jetbrains.plugins.textmate.language.syntax.lexer.TextMateHighlightingLexer},
   * that lexes files with unregistered (without index) element types and its
   * data storage ({@link org.jetbrains.plugins.textmate.language.syntax.lexer.TextMateLexerDataStorage}
   * serializes/deserializes them to/from strings. The storage is created in {@link org.jetbrains.plugins.textmate.language.syntax.highlighting.TextMateEditorHighlighterProvider.TextMateLexerEditorHighlighter}
   *
   * @return data storage for highlighter states
   */
  protected @NotNull DataStorage createStorage() {
    return myLexer instanceof RestartableLexer ? new StatefulTokenStorage() : new PlainTokenStorage();
  }

  protected @NotNull SegmentArrayWithData createSegments() {
    return new SegmentArrayWithData(createStorage());
  }

  protected final @Nullable Document getDocument() {
    if (ElfFeatureFlag.isEnabled() && myEditor instanceof Editor editor) {
      return editor.getElfDocument();
    }
    return myEditor != null ? myEditor.getDocument() : null;
  }

  protected final CharSequence getLexedText() {
    return myText;
  }

  protected @NotNull Lexer getLexer() {
    return myLexer;
  }

  protected boolean hasAdditionalData(int segmentIndex) {
    return false;
  }

  protected @NotNull TokenProcessor createTokenProcessor(
    int startIndex,
    @NotNull SegmentArrayWithData segments,
    @NotNull CharSequence text
  ) {
    return new TokenProcessor() {
      @Override
      public void addToken(int tokenIndex, int startOffset, int endOffset, long data, @NotNull IElementType tokenType) {
        segments.setElementAt(tokenIndex, startOffset, endOffset, data);
      }

      @SuppressWarnings("deprecation")
      @Override
      public void addToken(int tokenIndex, int startOffset, int endOffset, int data, @NotNull IElementType tokenType) {
        segments.setElementAt(tokenIndex, startOffset, endOffset, data);
      }
    };
  }

  /**
   * Computes highlighting fragments for text inserted at {@code offset}.
   */
  @ApiStatus.Internal
  public synchronized @NotNull List<Pair<TextRange, TextAttributes>> getAttributesFor(
    @NotNull Document document,
    int offset,
    @NotNull CharSequence s
  ) {
    return getAttributesFor(document, offset, offset, s);
  }

  /**
   * Computes highlighting fragments for a synthetic document produced by replacing {@code [replaceStartOffset, replaceEndOffset)}
   * with {@code s}.
   * <p>
   * The lexer runs on the temporary post-replacement text, but the result contains only token fragments that overlap the replacement
   * span in that text. Each returned range is expressed in offsets of the synthetic post-replacement text and clipped to
   * {@code [replaceStartOffset, replaceStartOffset + s.length()]}.
   */
  @ApiStatus.Internal
  public synchronized @NotNull List<Pair<TextRange, TextAttributes>> getAttributesFor(
    @NotNull Document document,
    int replaceStartOffset,
    int replaceEndOffset,
    @NotNull CharSequence s
  ) {
    CharSequence newCharSequence = StringUtil.replaceSubSequence(
      document.getImmutableCharSequence(),
      replaceStartOffset,
      replaceEndOffset,
      s
    );
    var lexerWrapper = getLexerWrapper(newCharSequence, replaceStartOffset);
    long data;
    List<Pair<TextRange, TextAttributes>> result = new ArrayList<>();
    while (lexerWrapper.getTokenType() != null) {
      int lexerState = lexerWrapper.getState();
      data = mySegments.packTokenData(lexerWrapper.getTokenType(), lexerState, canRestart(lexerState));
      if (lexerWrapper.getTokenEnd() > replaceStartOffset) {
        int start = Math.max(replaceStartOffset, lexerWrapper.getTokenStart());
        int end = Math.min(lexerWrapper.getTokenEnd(), replaceStartOffset + s.length());
        TextAttributes attributes = getAttributes(mySegments.unpackToken(data));
        result.add(Pair.create(TextRange.create(start, end), attributes));
      }
      if (lexerWrapper.getTokenEnd() >= replaceStartOffset + s.length()) {
        break;
      }
      lexerWrapper.advance();
    }
    return result;
  }

  final synchronized void resetText(@NotNull CharSequence text) {
    myText = null;
    doSetText(text);
  }

  /**
   * @return last updated offset - used by LazyLexerEditorHighlighter to optimize bulk updates
   */
  int incrementalUpdate(int eventOffset, int eventOldLength, int eventNewLength, @NotNull Document document) {
    CharSequence text = document.getImmutableCharSequence();
    if (mySegments.getSegmentCount() == 0 || mySegments.getLastValidOffset() < eventOffset) {
      setText(text);
      return text.length();
    }
    myText = text;
    int segmentIndex = mySegments.findSegmentIndex(eventOffset) - 2;
    int oldStartIndex = Math.max(0, segmentIndex);
    int startIndex = oldStartIndex;
    long data;
    do {
      data = mySegments.getSegmentTokenData(startIndex);
      if (isInitialState(data) || startIndex == 0) break;
      startIndex--;
    } while (true);
    int startOffset = mySegments.getSegmentStart(startIndex);
    int initialState;
    int textLength = text.length();
    if (startOffset == 0 && myLexer instanceof RestartableLexer lexer) {
      initialState = lexer.getStartState();
      myLexer.start(text, startOffset, text.length(), initialState);
    } else {
      if (myLexer instanceof RestartableLexer lexer) {
        initialState = mySegments.unpackState(mySegments.getSegmentTokenData(startIndex));
        lexer.start(text, startOffset, text.length(), initialState, createTokenIterator(startIndex));
      } else {
        initialState = myInitialState;
        myLexer.start(text, startOffset, text.length(), initialState);
      }
    }
    Lexer lexerWrapper = new ValidatingLexerWrapper(myLexer);
    for (IElementType tokenType = lexerWrapper.getTokenType(); tokenType != null; tokenType = lexerWrapper.getTokenType()) {
      if (startIndex >= oldStartIndex) {
        break;
      }
      int lexerState = lexerWrapper.getState();
      int tokenStart = lexerWrapper.getTokenStart();
      int tokenEnd = lexerWrapper.getTokenEnd();
      data = mySegments.packTokenData(tokenType, lexerState, canRestart(lexerState));
      if (mySegments.getSegmentStart(startIndex) != tokenStart ||
          mySegments.getSegmentEnd(startIndex) != tokenEnd ||
          mySegments.getSegmentTokenData(startIndex) != data) {
        break;
      }
      startIndex++;
      lexerWrapper.advance();
    }
    /*
      Highlighting lexer is expected to periodically return to its "initial state" and
      so to denote valid starting points for incremental highlighting.

      If this requirement is unfulfilled, document has to be always re-analyzed from the beginning
      up to the point of modification,  which can hog CPU and make typing / editing very sluggish,
      especially at large offsets (with at least O(n) time complexity).

      As the faulty lexer implementations otherwise behave normally, it's often hard to spot the problem in the wild.
      Despite adding LexerTestCase.checkCorrectRestart and LexerTestCase.checkZeroState checks and fixing many lexers,
      it's still not so unusual to discover a further broken lexer through pure luck.

      The following runtime check reports cases when document has to be re-analyzed from 0 offset and
      the number of traversed tokens is greater than a predefined threshold.

      Because many highlighting lexers are implemented via the LayeredLexer which forces non-initial state
      (and thus suppresses incrementality) within layers, some false-positives are probable.
      For example, it's possible to trigger the warning by creating a file with a really large comment
      right at the beginning, and then to modify text at the end of that comment.
      However, this seems to be a rather unusual use case, so that the gain from detecting faulty
      lexers (including third-party ones) justifies the check.

      In a sense, the warning is always righteous, as even with proper layered lexers there really is
      no incrementality within layers, which might lead to performance problem in corresponding cases.
     */
    if (ApplicationManager.getApplication().isInternal() &&
        startOffset == 0 &&
        startIndex > LEXER_INCREMENTALITY_THRESHOLD) {
      Class<?> lexerClass = myLexer.getClass();
      if (!NON_INCREMENTAL_LEXERS.contains(lexerClass)) {
        String message = "%s is probably not incremental: no initial state throughout %d tokens".formatted(
          lexerClass.getName(),
          startIndex
        );
        LOG.warn(message);
        NON_INCREMENTAL_LEXERS.add(lexerClass);
      }
    }
    startOffset = mySegments.getSegmentStart(startIndex);
    SegmentArrayWithData insertSegments = new SegmentArrayWithData(mySegments.createStorage());
    int repaintEnd = -1;
    int insertSegmentCount = 0;
    int oldEndIndex = -1;
    int shift = eventNewLength - eventOldLength;
    int newEndOffset = eventOffset + eventNewLength;
    int lastSegmentOffset = mySegments.getLastValidOffset();
    for (
      IElementType tokenType = lexerWrapper.getTokenType();
      tokenType != null;
      tokenType = lexerWrapper.getTokenType()
    ) {
      int lexerState = lexerWrapper.getState();
      int tokenStart = lexerWrapper.getTokenStart();
      int tokenEnd = lexerWrapper.getTokenEnd();
      data = mySegments.packTokenData(tokenType, lexerState, canRestart(lexerState));
      int shiftedTokenStart = tokenStart - shift;
      if (tokenStart >= newEndOffset &&
          shiftedTokenStart < lastSegmentOffset &&
          canRestart(lexerState)) {
        int index = mySegments.findSegmentIndex(shiftedTokenStart);
        if (mySegments.getSegmentStart(index) == shiftedTokenStart &&
            mySegments.getSegmentTokenData(index) == data) {
          repaintEnd = tokenStart;
          oldEndIndex = index;
          break;
        }
      }
      insertSegments.setElementAt(insertSegmentCount, tokenStart, tokenEnd, data);
      insertSegmentCount++;
      lexerWrapper.advance();
    }
    if (repaintEnd > 0) {
      while (insertSegmentCount > 0 && oldEndIndex > startIndex) {
        if (!segmentsEqual(mySegments, oldEndIndex - 1, insertSegments, insertSegmentCount - 1, shift) ||
            hasAdditionalData(oldEndIndex - 1)) {
          break;
        }
        insertSegmentCount--;
        oldEndIndex--;
        repaintEnd = insertSegments.getSegmentStart(insertSegmentCount);
        insertSegments.remove(insertSegmentCount, insertSegmentCount + 1);
      }
    }
    if (repaintEnd == -1) {
      repaintEnd = textLength;
    }
    if (oldEndIndex < 0) {
      oldEndIndex = mySegments.getSegmentCount();
    }
    mySegments.shiftSegments(oldEndIndex, shift);
    mySegments.replace(startIndex, oldEndIndex, insertSegments);
    if (insertSegmentCount != 0) {
      if (oldEndIndex != startIndex + 1 ||
          insertSegmentCount != 1 ||
          data != mySegments.getSegmentTokenData(startIndex)) {
        myEditor.repaint(startOffset, repaintEnd);
      }
    }
    return repaintEnd;
  }

  @NotNull
  TextAttributes convertAttributes(TextAttributesKey @NotNull [] keys) {
    return LayeredTextAttributes.create(getScheme(), keys);
  }

  private void doSetText(@NotNull CharSequence text) {
    if (Comparing.equal(myText, text)) {
      return;
    }
    text = ImmutableCharSequence.asImmutable(text);
    SegmentArrayWithData tempSegments = createSegments();
    TokenProcessor processor = createTokenProcessor(0, tempSegments, text);
    boolean addsLongData = addsLongData(processor);
    int textLength = text.length();
    Lexer lexerWrapper = new ValidatingLexerWrapper(myLexer);
    lexerWrapper.start(
      text,
      0,
      textLength,
      myLexer instanceof RestartableLexer lexer ? lexer.getStartState() : myInitialState
    );
    int i = 0;
    while (true) {
      IElementType tokenType = lexerWrapper.getTokenType();
      if (tokenType == null) {
        break;
      }
      int state = lexerWrapper.getState();
      if (addsLongData) {
        long data = tempSegments.packTokenData(tokenType, state, canRestart(state));
        processor.addToken(i, lexerWrapper.getTokenStart(), lexerWrapper.getTokenEnd(), data, tokenType);
      }
      else {
        @SuppressWarnings("deprecation")
        int legacyData = tempSegments.packData(tokenType, state, canRestart(state));
        processor.addToken(i, lexerWrapper.getTokenStart(), lexerWrapper.getTokenEnd(), legacyData, tokenType);
      }
      i++;
      if (i % 1024 == 0) {
        ProgressManager.checkCanceled();
      }
      lexerWrapper.advance();
    }
    myText = text;
    mySegments = tempSegments;
    processor.finish();
    if (textLength > 0) {
      if (mySegments.getSegmentCount() == 0 ||
          mySegments.getSegmentEnd(mySegments.getSegmentCount() - 1) != textLength) {
        throw new IllegalStateException("Unexpected termination offset for lexer " + myLexer);
      }
    }
    if (myEditor != null && !ApplicationManager.getApplication().isHeadlessEnvironment()) {
      UIUtil.invokeLaterIfNeeded(() -> myEditor.repaint(0, textLength));
    }
  }

  private @NotNull TextAttributes getAttributes(@NotNull IElementType tokenType) {
    TextAttributes attributes = myAttributesState.attributes().get(tokenType);
    if (attributes != null) {
      return attributes;
    }
    return addAttributes(tokenType);
  }

  private TextAttributes addAttributes(IElementType tokenType) {
    TextAttributesKey[] keys = getAttributesKeys(tokenType);
    AttributesState state = updateAttributesState(current -> {
      if (current.attributes().get(tokenType) != null) {
        return current;
      }
      // let's fetch syntax highlighter attributes for token and merge them with "TEXT" attribute of current color scheme
      return current.withAttributes(tokenType, LayeredTextAttributes.create(current.scheme(), keys));
    });
    return state.attributes().get(tokenType);
  }

  private TextAttributesKey @NotNull [] getAttributesKeys(@NotNull IElementType tokenType) {
    TextAttributesKey[] keys = myAttributesState.keys().get(tokenType);
    if (keys != null) {
      return keys;
    }
    return addAttributesKeys(tokenType);
  }

  private TextAttributesKey[] addAttributesKeys(IElementType tokenType) {
    TextAttributesKey[] keys = myHighlighter.getTokenHighlights(tokenType);
    AttributesState state = updateAttributesState(current -> {
      if (current.keys().get(tokenType) != null) {
        return current;
      }
      return current.withKeys(tokenType, keys);
    });
    return state.keys().get(tokenType);
  }

  /**
   * Applies {@code operation} to the current attributes state and publishes the result, and returns the published state.
   */
  private AttributesState updateAttributesState(UnaryOperator<AttributesState> operation) {
    while (true) {
      AttributesState prev = myAttributesState;
      AttributesState next = operation.apply(prev);
      if (next == prev || ATTRIBUTES_STATE_UPDATER.compareAndSet(this, prev, next)) {
        return next;
      }
    }
  }

  private @NotNull List<IElementType> getTokenType(@NotNull CharSequence text, int offset) {
    var lexerWrapper = getLexerWrapper(text, offset);
    long data;
    IElementType tokenType1 = null;
    IElementType tokenType2 = null;
    while (lexerWrapper.getTokenType() != null) {
      int lexerState = lexerWrapper.getState();
      data = mySegments.packTokenData(lexerWrapper.getTokenType(), lexerState, canRestart(lexerState));
      if (tokenType1 == null && lexerWrapper.getTokenEnd() >= offset) {
        tokenType1 = mySegments.unpackToken(data);
      }
      if (lexerWrapper.getTokenEnd() >= offset + 1) {
        tokenType2 = mySegments.unpackToken(data);
        break;
      }
      lexerWrapper.advance();
    }
    return Arrays.asList(tokenType1, tokenType2);
  }

  // TODO Unify with LexerEditorHighlighter.documentChanged
  private @NotNull Lexer getLexerWrapper(@NotNull CharSequence text, int offset) {
    int startOffset = 0;
    long data = 0;
    boolean isDataSet = false;
    int oldStartIndex = 0;
    int startIndex = 0;
    if (offset > 0 && mySegments.getSegmentCount() > 0) {
      int segmentIndex = mySegments.findSegmentIndex(offset - 1) - 2;
      oldStartIndex = Math.max(0, segmentIndex);
      startIndex = oldStartIndex;
      do {
        data = mySegments.getSegmentTokenData(startIndex);
        isDataSet = true;
        if (isInitialState(data) || startIndex == 0) {
          break;
        }
        startIndex--;
      } while (true);
      startOffset = mySegments.getSegmentStart(startIndex);
    }
    int state;
    if (myLexer instanceof RestartableLexer lexer) {
      if (isDataSet) {
        state = mySegments.unpackState(data);
      } else {
        state = lexer.getStartState();
      }
    } else {
      state = myInitialState;
    }
    if (startOffset == 0 && myLexer instanceof RestartableLexer lexer) {
      myLexer.start(text, startOffset, text.length(), lexer.getStartState());
    } else {
      if (myLexer instanceof RestartableLexer lexer) {
        lexer.start(text, startOffset, text.length(), state, createTokenIterator(startIndex));
      } else {
        myLexer.start(text, startOffset, text.length(), state);
      }
    }
    Lexer lexerWrapper = new ValidatingLexerWrapper(myLexer);
    while (lexerWrapper.getTokenType() != null) {
      if (startIndex >= oldStartIndex) {
        break;
      }
      int tokenStart = lexerWrapper.getTokenStart();
      int lexerState = lexerWrapper.getState();
      int tokenEnd = lexerWrapper.getTokenEnd();
      data = mySegments.packTokenData(lexerWrapper.getTokenType(), lexerState, canRestart(lexerState));
      if (mySegments.getSegmentStart(startIndex) != tokenStart ||
          mySegments.getSegmentEnd(startIndex) != tokenEnd ||
          mySegments.getSegmentTokenData(startIndex) != data) {
        break;
      }
      startIndex++;
      lexerWrapper.advance();
    }
    return lexerWrapper;
  }

  private boolean isInSyncWithDocument() {
    Document document = getDocument();
    return document == null ||
           document.getTextLength() == 0 ||
           mySegments.getSegmentCount() > 0;
  }

  private boolean isInitialState(long data) {
    if (myLexer instanceof RestartableLexer lexer) {
      int state = mySegments.unpackState(data);
      return lexer.isRestartableState(state);
    }
    return mySegments.unpackRestartable(data);
  }

  private boolean canRestart(int lexerState) {
    if (myLexer instanceof RestartableLexer lexer) {
      return lexer.isRestartableState(lexerState);
    }
    return lexerState == myInitialState;
  }

  private static boolean segmentsEqual(
    @NotNull SegmentArrayWithData a1,
    int idx1,
    @NotNull SegmentArrayWithData a2,
    int idx2,
    int offsetShift
  ) {
    return a1.getSegmentStart(idx1) + offsetShift == a2.getSegmentStart(idx2) &&
           a1.getSegmentEnd(idx1) + offsetShift == a2.getSegmentEnd(idx2) &&
           a1.getSegmentTokenData(idx1) == a2.getSegmentTokenData(idx2);
  }

  private @NotNull TokenIterator createTokenIterator(int start) {
    return new TokenIterator() {
      @Override
      public int getStartOffset(int index) {
        return mySegments.getSegmentStart(index);
      }

      @Override
      public int getEndOffset(int index) {
        return mySegments.getSegmentEnd(index);
      }

      @Override
      public @NotNull IElementType getType(int index) {
        return mySegments.unpackToken(mySegments.getSegmentTokenData(index));
      }

      @Override
      public int getState(int index) {
        return mySegments.unpackState(mySegments.getSegmentTokenData(index));
      }

      @Override
      public int getTokenCount() {
        return mySegments.getSegmentCount();
      }

      @Override
      public int initialTokenIndex() {
        return start;
      }
    };
  }

  @Override
  public @NonNls String toString() {
    String lexerType = myLexer.getClass() == FlexAdapter.class ? myLexer.toString() : myLexer.getClass().getName();
    return "%s(%s): '%s'".formatted(getClass().getName(), lexerType, myLexer.getBufferSequence());
  }

  public class HighlighterIteratorImpl implements HighlighterIterator {
    private int mySegmentIndex;
    /**
     * The text attributes of the token types with an index, from the creation of this iterator or from its last miss in this table.
     */
    private TokenTypeTable<TextAttributes> myAttributesTable;

    HighlighterIteratorImpl(int startOffset) {
      mySegmentIndex = getSegmentIndex(mySegments, startOffset);
      myAttributesTable = myAttributesState.attributes();
    }

    public int currentIndex() {
      return mySegmentIndex;
    }

    public HighlighterClient getClient() {
      return LexerEditorHighlighter.this.getClient();
    }

    @Override
    public Document getDocument() {
      return LexerEditorHighlighter.this.getDocument();
    }

    @Override
    public TextAttributes getTextAttributes() {
      return getTextAttributes(mySegmentIndex);
    }

    /**
     * Moves the iterator forward over the next tokens whose text attributes are {@code attributes} or {@code otherAttributes}.
     * The move stops at the first token that ends at or after {@code limit}, and before a token with other attributes.
     * Returns the end of the current token after the move. The iterator must not be at the end.
     */
    @ApiStatus.Internal
    public int advanceOverAttributes(@NotNull TextAttributes attributes, @NotNull TextAttributes otherAttributes, int limit) {
      SegmentArrayWithData segments = mySegments;
      int lastIndex = segments.getSegmentCount() - 1;
      int index = mySegmentIndex;
      int end = segments.getSegmentEnd(index);
      // The indices of two token types whose attributes are one of the given attributes. A token of such a type needs no lookup.
      int knownType = -1;
      int otherKnownType = -1;
      while (end < limit && index < lastIndex) {
        int type = segments.unpackTokenIndex(segments.getSegmentTokenData(index + 1));
        if (type < 0 || type != knownType && type != otherKnownType) {
          TextAttributes next = getTextAttributes(index + 1);
          if (next != attributes && next != otherAttributes) {
            break;
          }
          if (type >= 0) {
            otherKnownType = knownType;
            knownType = type;
          }
        }
        index++;
        end = segments.getSegmentEnd(index);
      }
      mySegmentIndex = index;
      return end;
    }

    private TextAttributes getTextAttributes(int segmentIndex) {
      int index = mySegments.unpackTokenIndex(mySegments.getSegmentTokenData(segmentIndex));
      if (index < 0) {
        return getAttributes(getTokenType(segmentIndex));
      }
      TextAttributes attributes = myAttributesTable.getByIndex(index);
      if (attributes != null) {
        return attributes;
      }
      attributes = getAttributes(getTokenType(segmentIndex));
      myAttributesTable = myAttributesState.attributes();
      return attributes;
    }

    @Override
    public TextAttributesKey @NotNull [] getTextAttributesKeys() {
      return getAttributesKeys(getTokenType());
    }

    @Override
    public int getStart() {
      return mySegments.getSegmentStart(mySegmentIndex);
    }

    @Override
    public int getEnd() {
      return mySegments.getSegmentEnd(mySegmentIndex);
    }

    @Override
    public IElementType getTokenType() {
      return getTokenType(mySegmentIndex);
    }

    private IElementType getTokenType(int segmentIndex) {
      try {
        return mySegments.unpackToken(mySegments.getSegmentTokenData(segmentIndex));
      } catch (IllegalStateException e) {
        throw new InvalidStateException(LexerEditorHighlighter.this, "wrong state", e);
      }
    }

    @Override
    public void advance() {
      mySegmentIndex++;
    }

    @Override
    public void retreat() {
      mySegmentIndex--;
    }

    @Override
    public boolean atEnd() {
      return mySegmentIndex >= mySegments.getSegmentCount() || mySegmentIndex < 0;
    }

    private int getSegmentIndex(@NotNull SegmentArrayWithData segments, int startOffset) {
      if (startOffset < 0 || startOffset > segments.getLastValidOffset()) {
        throw new IllegalArgumentException(
          "Invalid offset: " + startOffset + "; mySegments.getLastValidOffset()=" + segments.getLastValidOffset()
        );
      }
      try {
        int index = segments.findSegmentIndex(startOffset, myLastFoundSegmentIndex);
        myLastFoundSegmentIndex = index;
        return index;
      } catch (IllegalStateException e) {
        throw new InvalidStateException(LexerEditorHighlighter.this, "wrong state", e);
      }
    }
  }

  public static final class InvalidStateException extends RuntimeException implements ExceptionWithAttachments {
    private final Attachment[] myAttachments;

    private InvalidStateException(
      @NotNull LexerEditorHighlighter highlighter,
      @NotNull String message,
      @NotNull Throwable cause
    ) {
      super(getMessage(highlighter, message), cause);
      Attachment attachment = new Attachment("content.txt", highlighter.myLexer.getBufferSequence().toString());
      myAttachments = new Attachment[] { attachment };
    }

    @Override
    public Attachment @NotNull [] getAttachments() {
      return myAttachments;
    }

    private static @NotNull String getMessage(@NotNull LexerEditorHighlighter highlighter, @NotNull String message) {
      String lexerType = highlighter.myLexer.getClass() == FlexAdapter.class
                         ? highlighter.myLexer.toString()
                         : highlighter.myLexer.getClass().getName();
      return "%s(%s): %s".formatted(highlighter.getClass().getName(), lexerType, message);
    }
  }

  /**
   * The color scheme, the text attributes of the token types in it, and the attribute keys of the token types.
   */
  private record AttributesState(
    EditorColorsScheme scheme,
    TokenTypeTable<TextAttributes> attributes,
    TokenTypeTable<TextAttributesKey[]> keys
  ) {
    /**
     * Returns the state of {@code newScheme} with the attribute keys of this state and no text attributes.
     */
    AttributesState withScheme(EditorColorsScheme newScheme) {
      return new AttributesState(newScheme, TokenTypeTable.empty(), keys);
    }

    /**
     * Returns this state with {@code tokenAttributes} for {@code tokenType}.
     */
    AttributesState withAttributes(IElementType tokenType, TextAttributes tokenAttributes) {
      return new AttributesState(scheme, attributes.with(tokenType, tokenAttributes), keys);
    }

    /**
     * Returns this state with {@code tokenKeys} for {@code tokenType}.
     */
    AttributesState withKeys(IElementType tokenType, TextAttributesKey[] tokenKeys) {
      return new AttributesState(scheme, attributes, keys.with(tokenType, tokenKeys));
    }
  }
}

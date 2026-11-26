// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.ex.util;

import com.intellij.openapi.diagnostic.Attachment;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.RangeMarker;
import com.intellij.openapi.editor.colors.EditorColorsScheme;
import com.intellij.openapi.editor.colors.TextAttributesKey;
import com.intellij.openapi.editor.event.DocumentEvent;
import com.intellij.openapi.editor.highlighter.HighlighterClient;
import com.intellij.openapi.editor.highlighter.HighlighterIterator;
import com.intellij.openapi.editor.impl.DocumentImpl;
import com.intellij.openapi.editor.markup.TextAttributes;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileTypes.SyntaxHighlighter;
import com.intellij.openapi.fileTypes.SyntaxHighlighterBase;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Comparing;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.tree.IElementType;
import com.intellij.util.ArrayUtil;
import com.intellij.util.SmartList;
import com.intellij.util.containers.FactoryMap;
import com.intellij.util.text.MergingCharSequence;
import it.unimi.dsi.fastutil.ints.Int2IntMap;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntList;
import it.unimi.dsi.fastutil.objects.Object2IntMap;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public class LayeredLexerEditorHighlighter extends LexerEditorHighlighter {
  private static final Logger LOG = Logger.getInstance(LayeredLexerEditorHighlighter.class);
  private final Map<IElementType, LayerDescriptor> myTokensToLayer = new HashMap<>();

  public LayeredLexerEditorHighlighter(@NotNull SyntaxHighlighter highlighter, @NotNull EditorColorsScheme scheme) {
    super(highlighter, scheme);
  }

  @Override
  protected @NotNull SegmentArrayWithData createSegments() {
    return new MappingSegments(createStorage());
  }

  private @NotNull MappingSegments getMappingSegments() {
    return (MappingSegments) getSegments();
  }

  public synchronized void registerLayer(@NotNull IElementType tokenType, @NotNull LayerDescriptor layerHighlighter) {
    myTokensToLayer.put(tokenType, layerHighlighter);
    getSegments().removeAll();
  }

  private final class LightMapper {
    final Mapper mapper;
    final StringBuilder text = new StringBuilder();
    final IntList lengths = new IntArrayList();
    final List<IElementType> tokenTypes = new ArrayList<>();
    final Int2IntMap index2Global = new Int2IntOpenHashMap();
    private final String mySeparator;
    final int insertOffset;
    int replaceEnd;

    LightMapper(@NotNull Mapper mapper, int insertOffset) {
      this.mapper = mapper;
      mySeparator = mapper.mySeparator;
      this.insertOffset = insertOffset;
      replaceEnd = insertOffset;
    }

    void addToken(@NotNull CharSequence tokenText, @NotNull IElementType tokenType, int globalIndex) {
      index2Global.put(tokenTypes.size(), globalIndex);
      text.append(mySeparator).append(tokenText);
      lengths.add(tokenText.length());
      tokenTypes.add(tokenType);
    }

    void finish() {
      assert insertOffset >= 0;
      DocumentImpl document = mapper.doc;
      document.replaceString(insertOffset, replaceEnd, text);
      int start = insertOffset;
      for (int i = 0; i < tokenTypes.size(); i++) {
        IElementType type = tokenTypes.get(i);
        int len = lengths.getInt(i);
        start += mySeparator.length();
        int globalIndex = index2Global.get(i);
        MappedRange[] ranges = getMappingSegments().myRanges;
        checkNull(type, ranges[globalIndex]);
        ranges[globalIndex] = new MappedRange(mapper, document.createRangeMarker(start, start + len), type);
        start += len;
      }
    }

    private void checkNull(@NotNull IElementType type, @Nullable MappedRange range) {
      if (range != null) {
        Document mainDocument = getDocument();
        VirtualFile file = mainDocument == null ? null : FileDocumentManager.getInstance().getFile(mainDocument);
        LOG.error("Expected null range on " + type + ", found " + range + "; highlighter=" + getSyntaxHighlighter(),
                  new Attachment(file != null ? file.getName() : "editorText.txt", getLexedText().toString()));
      }
    }
  }

  @Override
  public void setText(@NotNull CharSequence text) {
    if (updateLayers()) {
      resetText(text);
    }
    else {
      super.setText(text);
    }
  }

  @Override
  protected @NotNull TokenProcessor createTokenProcessor(int startIndex, @NotNull SegmentArrayWithData segments, @NotNull CharSequence text) {
    MappingSegments mappingSegments = (MappingSegments)segments;
    return new TokenProcessor() {
      final Map<Mapper, LightMapper> docTexts = FactoryMap.create(key -> {
        MappedRange predecessor = key.findPredecessor(startIndex, mappingSegments);
        return new LightMapper(key, predecessor != null ? predecessor.range.getEndOffset() : 0);
      });
      DataStorage legacyCodec;

      @Override
      public void addToken(int tokenIndex, int startOffset, int endOffset, long data, @NotNull IElementType tokenType) {
        mappingSegments.setElementLight(tokenIndex, startOffset, endOffset, data);
        Mapper mapper = mappingSegments.getMappingDocument(tokenType);
        if (mapper != null) {
          docTexts.get(mapper).addToken(text.subSequence(startOffset, endOffset), tokenType, tokenIndex);
        }
      }

      @SuppressWarnings("deprecation")
      @Override
      public void addToken(int tokenIndex, int startOffset, int endOffset, int data, @NotNull IElementType tokenType) {
        if (legacyCodec == null) {
          legacyCodec = mappingSegments.createStorage();
        }
        addToken(tokenIndex, startOffset, endOffset, legacyCodec.fromLegacyData(data), tokenType);
      }

      @Override
      public void finish() {
        docTexts.keySet().forEach(mapper -> mappingSegments.freezeHighlighter(mapper));
        for (LightMapper mapper : docTexts.values()) {
          mapper.finish();
        }
      }
    };
  }

  protected boolean updateLayers() { return false; }

  protected boolean updateLayers(@NotNull DocumentEvent e) { return updateLayers(); }

  @SuppressWarnings("NonSynchronizedMethodOverridesSynchronizedMethod")
  @Override
  public void documentChanged(@NotNull DocumentEvent e) {
    // do NOT synchronize before updateLayers due to deadlock with PsiLock
    boolean changed = updateLayers(e);

    //noinspection SynchronizeOnThis
    synchronized (this) {
      if (changed) {
        super.setText(e.getDocument().getImmutableCharSequence());
      }
      else {
        super.documentChanged(e);
      }
    }
  }

  @Override
  public @NotNull HighlighterIterator createIterator(int startOffset) {
    //noinspection SynchronizeOnThis
    synchronized (this) {
      return new LayeredHighlighterIteratorImpl(startOffset);
    }
  }

  public @NotNull HighlighterIterator createBaseIterator(int startOffset) {
    return super.createIterator(startOffset);
  }

  private final class MappingSegments extends SegmentArrayWithData {
    private MappedRange[] myRanges = new MappedRange[INITIAL_SIZE];
    private final Map<LayerDescriptor, Mapper> myLayerBuffers = new HashMap<>();
    private @Nullable Set<LazyLexerEditorHighlighter> myFreezedHighlighters;

    private MappingSegments(@NotNull DataStorage o) {
      super(o);
    }

    @Nullable
    Mapper getMappingDocument(@NotNull IElementType token) {
      LayerDescriptor descriptor = myTokensToLayer.get(token);
      if (descriptor == null) return null;

      Mapper mapper = myLayerBuffers.get(descriptor);
      if (mapper == null) {
        mapper = new Mapper(descriptor);
        myLayerBuffers.put(descriptor, mapper);
      }

      return mapper;
    }

    @Override
    public void removeAll() {
      if (mySegmentCount != 0) {
        Arrays.fill(myRanges, null);
      }

      myLayerBuffers.clear();

      super.removeAll();
    }

    @Override
    public void replace(int startIndex, int endIndex, @NotNull SegmentArrayWithData newData) {
      withFreezedHighlighters(() -> replaceMappings(startIndex, endIndex, newData));
    }

    private void replaceMappings(int startIndex, int endIndex, @NotNull SegmentArrayWithData newData) {
      int newStart = 0;
      int newEnd = newData.getSegmentCount();
      while (startIndex < endIndex && newStart < newEnd && canReuseMapping(startIndex, newData, newStart)) {
        setElementLight(startIndex++, newData.getSegmentStart(newStart), newData.getSegmentEnd(newStart), newData.getSegmentTokenData(newStart));
        newStart++;
      }
      while (startIndex < endIndex && newStart < newEnd && canReuseMapping(endIndex - 1, newData, newEnd - 1)) {
        endIndex--;
        newEnd--;
        setElementLight(endIndex, newData.getSegmentStart(newEnd), newData.getSegmentEnd(newEnd), newData.getSegmentTokenData(newEnd));
      }
      if (startIndex == endIndex && newStart == newEnd) return;
      if (newStart == 0 && newEnd == newData.getSegmentCount()) {
        replaceMappingRange(startIndex, endIndex, newData);
        return;
      }
      SegmentArrayWithData middle = new SegmentArrayWithData(newData.createStorage());
      for (int i = newStart; i < newEnd; i++) {
        middle.setElementAt(i - newStart, newData.getSegmentStart(i), newData.getSegmentEnd(i), newData.getSegmentTokenData(i));
      }
      replaceMappingRange(startIndex, endIndex, middle);
    }

    private void replaceMappingRange(int startIndex, int endIndex, @NotNull SegmentArrayWithData newData) {
      Map<Mapper, LightMapper> replacements = FactoryMap.create(mapper -> {
        MappedRange predecessor = mapper.findPredecessor(startIndex, this);
        return new LightMapper(mapper, predecessor != null ? predecessor.range.getEndOffset() : 0);
      });
      for (int i = startIndex; i < endIndex; i++) {
        MappedRange range = myRanges[i];
        if (range != null && range.range.isValid()) {
          replacements.get(range.mapper).replaceEnd = range.range.getEndOffset();
          range.range.dispose();
        }
      }
      int newCount = newData.getSegmentCount();
      for (int i = 0; i < newCount; i++) {
        IElementType token = unpackToken(newData.getSegmentTokenData(i));
        Mapper mapper = getMappingDocument(token);
        if (mapper != null) {
          CharSequence text = getLexedText().subSequence(newData.getSegmentStart(i), newData.getSegmentEnd(i));
          replacements.get(mapper).addToken(text, token, startIndex + i);
        }
      }
      if (startIndex < endIndex) {
        removeRange(myRanges, startIndex, endIndex);
        super.remove(startIndex, endIndex);
      }
      if (newCount > 0) {
        super.insert(newData, startIndex);
        myRanges = insert(myRanges, new MappedRange[newCount], startIndex, newCount);
      }
      replacements.keySet().forEach(this::freezeHighlighter);
      replacements.values().forEach(LightMapper::finish);
    }

    private boolean canReuseMapping(int oldIndex, @NotNull SegmentArrayWithData newData, int newIndex) {
      IElementType token = unpackToken(newData.getSegmentTokenData(newIndex));
      Mapper mapper = getMappingDocument(token);
      MappedRange oldMapping = myRanges[oldIndex];
      if (oldMapping == null) return mapper == null;
      if (oldMapping.mapper != mapper || oldMapping.outerToken != token || !oldMapping.range.isValid()) return false;
      return Comparing.equal(mapper.doc.getCharsSequence().subSequence(oldMapping.range.getStartOffset(), oldMapping.range.getEndOffset()),
                             getLexedText().subSequence(newData.getSegmentStart(newIndex), newData.getSegmentEnd(newIndex)));
    }

    @Override
    public void setElementAt(int i, int startOffset, int endOffset, long data) {
      setElementLight(i, startOffset, endOffset, data);
      MappedRange range = myRanges[i];
      if (range != null) {
        freezeHighlighter(range.mapper);
        range.mapper.removeMapping(range);
        myRanges[i] = null;
      }
      updateMappingForToken(i);
    }

    private void setElementLight(int i, int startOffset, int endOffset, long data) {
      super.setElementAt(i, startOffset, endOffset, data);
      myRanges = LayeredLexerEditorHighlighter.reallocateArray(myRanges, i + 1);
    }

    @Override
    @SuppressWarnings("SSBasedInspection")
    public void remove(int startIndex, int endIndex) {
      Object2IntOpenHashMap<Mapper> mins = new Object2IntOpenHashMap<>(endIndex - startIndex);
      mins.defaultReturnValue(-1);
      Object2IntOpenHashMap<Mapper> maxs = new Object2IntOpenHashMap<>(endIndex - startIndex);
      maxs.defaultReturnValue(-1);

      for (int i = startIndex; i < endIndex; i++) {
        MappedRange range = myRanges[i];
        if (range != null && range.range.isValid()) {
          Mapper mapper = range.mapper;
          int currentMin = mins.getOrDefault(mapper, Integer.MAX_VALUE);
          mins.put(mapper, Math.min(currentMin, range.range.getStartOffset()));
          int currentMax = maxs.getOrDefault(mapper, 0);
          maxs.put(mapper, Math.max(currentMax, range.range.getEndOffset()));
        }

        myRanges[i] = null;
      }
      for (Object2IntMap.Entry<Mapper> entry : maxs.object2IntEntrySet()) {
        Mapper mapper = entry.getKey();
        int max = entry.getIntValue();
        freezeHighlighter(mapper);
        int min = mins.getInt(mapper);
        mapper.doc.deleteString(min - mapper.mySeparator.length(), max);
      }

      removeRange(myRanges, startIndex, endIndex);
      super.remove(startIndex, endIndex);
    }

    @Override
    protected void replace(int startOffset, @NotNull SegmentArrayWithData data, int len) {
      super.replace(startOffset, data, len);
      for (int i = startOffset; i < startOffset + len; i++) {
        updateMappingForToken(i);
      }
    }

    private MappedRange @NotNull [] insert(MappedRange @NotNull [] array,
                                           MappedRange @NotNull [] insertArray,
                                           int startIndex,
                                           int insertLength) {
      MappedRange[] newArray = LayeredLexerEditorHighlighter.reallocateArray(array, mySegmentCount + insertLength);
      if (startIndex < mySegmentCount) {
        System.arraycopy(newArray, startIndex, newArray, startIndex + insertLength, mySegmentCount - startIndex);
      }
      System.arraycopy(insertArray, 0, newArray, startIndex, insertLength);
      return newArray;
    }

    private <T> void removeRange(T @NotNull [] array, int startIndex, int endIndex) {
      if (endIndex < mySegmentCount) {
        System.arraycopy(array, endIndex, array, startIndex, mySegmentCount - endIndex);
      }
      Arrays.fill(array, mySegmentCount - (endIndex - startIndex), mySegmentCount, null);
    }

    @Override
    public void insert(@NotNull SegmentArrayWithData segmentArray, int startIndex) {
      synchronized (LayeredLexerEditorHighlighter.this) {
        super.insert(segmentArray, startIndex);

        int newCount = segmentArray.getSegmentCount();
        MappedRange[] newRanges = new MappedRange[newCount];

        myRanges = insert(myRanges, newRanges, startIndex, newCount);

        int endIndex = startIndex + segmentArray.getSegmentCount();

        TokenProcessor processor = createTokenProcessor(startIndex, getSegments(), getLexedText());
        boolean addsLongData = addsLongData(processor);
        for (int i = startIndex; i < endIndex; i++) {
          long data = getSegmentTokenData(i);
          IElementType token = getSegments().unpackToken(data);
          if (addsLongData) {
            processor.addToken(i, getSegmentStart(i), getSegmentEnd(i), data, token);
          }
          else {
            @SuppressWarnings("deprecation")
            int legacyData = getSegmentData(i);
            processor.addToken(i, getSegmentStart(i), getSegmentEnd(i), legacyData, token);
          }
        }

        processor.finish();
      }
    }

    private void updateMappingForToken(int i) {
      long data = getSegmentTokenData(i);
      IElementType token = getSegments().unpackToken(data);
      Mapper mapper = getMappingDocument(token);
      MappedRange oldMapping = myRanges[i];
      if (mapper != null) {
        freezeHighlighter(mapper);
        if (oldMapping != null) {
          if (oldMapping.mapper == mapper && oldMapping.outerToken == token) {
            mapper.updateMapping(i, oldMapping);
          }
          else {
            oldMapping.mapper.removeMapping(oldMapping);
            myRanges[i] = mapper.insertMapping(i, token);
          }
        }
        else {
          myRanges[i] = mapper.insertMapping(i, token);
        }
      }
      else {
        if (oldMapping != null) {
          freezeHighlighter(oldMapping.mapper);
          oldMapping.mapper.removeMapping(oldMapping);
          myRanges[i] = null;
        }
      }
    }

    private void withFreezedHighlighters(@NotNull Runnable action) {
      if (myFreezedHighlighters != null) {
        action.run();
        return;
      }
      myFreezedHighlighters = new HashSet<>();
      try {
        action.run();
      }
      finally {
        myFreezedHighlighters.forEach(highlighter -> {
          try {
            highlighter.finishUpdate();
          }
          catch (IllegalStateException e) {
            LOG.error(e.getMessage() +
                      "\nLayer highlighter: " + highlighter.getSyntaxHighlighter() +
                      "\nTop level highlighter: " + LayeredLexerEditorHighlighter.this.getSyntaxHighlighter(), e,
                      new Attachment("layerTextAfterChange.txt", highlighter.getLexedText().toString()),
                      new Attachment("editorTextAfterChange.txt", getLexedText().toString()));
          }
        });
        myFreezedHighlighters = null;
      }
    }

    private void freezeHighlighter(@NotNull Mapper mapper) {
      if (myFreezedHighlighters != null && myFreezedHighlighters.add(mapper.highlighter)) {
        mapper.highlighter.beginUpdate();
      }
    }
  }

  private final class Mapper implements HighlighterClient {
    private final DocumentImpl doc;
    private final LazyLexerEditorHighlighter highlighter;
    private final String mySeparator;
    private final Map<IElementType, TextAttributes> myAttributesMap = new ConcurrentHashMap<>();
    private final Map<IElementType, TextAttributesKey[]> myKeysMap = new ConcurrentHashMap<>();
    private final @NotNull SyntaxHighlighter mySyntaxHighlighter;
    private final TextAttributesKey myBackground;


    private Mapper(@NotNull LayerDescriptor descriptor) {
      doc = new DocumentImpl("", true);

      mySyntaxHighlighter = descriptor.getLayerHighlighter();
      myBackground = descriptor.getBackgroundKey();
      highlighter = new LazyLexerEditorHighlighter(mySyntaxHighlighter, getScheme());
      mySeparator = descriptor.getTokenSeparator();
      highlighter.setEditor(this);
      doc.addDocumentListener(highlighter);
    }

    @NotNull TextAttributes getAttributes(IElementType tokenType) {
      IElementType notNulled = notNullize(tokenType);
      TextAttributes attrs = myAttributesMap.get(notNulled);
      if (attrs == null) {
        TextAttributesKey[] keys = getAttributesKeys(tokenType);
        attrs = convertAttributes(keys);
        myAttributesMap.put(notNulled, attrs);
      }
      return attrs;
    }

    // to avoid NPE in ConcurrentHashMap
    private static @NotNull IElementType notNullize(@Nullable IElementType type) {
      return type == null ? IElementType.NULL_ELEMENT_TYPE : type;
    }
    private @NotNull TextAttributesKey @NotNull [] getAttributesKeys(IElementType tokenType) {
      IElementType notNulled = notNullize(tokenType);
      TextAttributesKey[] keys = myKeysMap.get(notNulled);
      if (keys != null) {
        return keys;
      }
      // some SyntaxHighlighters implemented in so convoluted way that their getTokenHighlights() changed myKeysMap, so we can't call it inside computeIfAbsent to avoid CME
      TextAttributesKey[] syntaxTokens = tokenType == null ? TextAttributesKey.EMPTY_ARRAY : mySyntaxHighlighter.getTokenHighlights(tokenType);
      return myKeysMap.computeIfAbsent(notNulled, _ -> SyntaxHighlighterBase.pack(myBackground, syntaxTokens));
    }

    @NotNull HighlighterIterator createIterator(@NotNull MappedRange mapper, int shift) {
      int rangeStart = mapper.range.getStartOffset();
      int rangeEnd = mapper.range.getEndOffset();
      return new LimitedRangeHighlighterIterator(highlighter.createIterator(rangeStart + shift), rangeStart, rangeEnd);
    }

    @Override
    public Project getProject() {
      return getClient().getProject();
    }

    @Override
    public void repaint(int start, int end) {
      // TODO: map ranges to outer document
    }

    @Override
    public Document getDocument() {
      return LayeredLexerEditorHighlighter.this.getDocument();
    }

    void resetCachedTextAttributes() {
      // after color scheme was changed we need to reset cached attributes
      myAttributesMap.clear();
    }

    void updateMapping(int tokenIndex, @NotNull MappedRange oldMapping) {
      CharSequence tokenText = getTokenText(tokenIndex);

      int start = oldMapping.range.getStartOffset();
      int end = oldMapping.range.getEndOffset();
      if (Comparing.equal(doc.getCharsSequence().subSequence(start, end), tokenText)) return;

      doc.replaceString(start, end, tokenText);

      int newEnd = start + tokenText.length();
      if (oldMapping.range.getStartOffset() != start || oldMapping.range.getEndOffset() != newEnd) {
        assert oldMapping.range.getDocument() == doc;
        oldMapping.range.dispose();
        oldMapping.range = doc.createRangeMarker(start, newEnd);
      }
    }

    private @NotNull MappedRange insertMapping(int tokenIndex, @NotNull IElementType outerToken) {
      CharSequence tokenText = getTokenText(tokenIndex);

      int length = tokenText.length();

      MappedRange predecessor = findPredecessor(tokenIndex, getMappingSegments());

      int insertOffset = predecessor != null ? predecessor.range.getEndOffset() : 0;
      doc.insertString(insertOffset, new MergingCharSequence(mySeparator, tokenText));
      insertOffset += mySeparator.length();

      RangeMarker marker = doc.createRangeMarker(insertOffset, insertOffset + length);
      return new MappedRange(this, marker, outerToken);
    }

    private @NotNull CharSequence getTokenText(int tokenIndex) {
      return getLexedText().subSequence(getSegments().getSegmentStart(tokenIndex), getSegments().getSegmentEnd(tokenIndex));
    }

    @Nullable
    MappedRange findPredecessor(int token, @NotNull MappingSegments segments) {
      token--;
      while (token >= 0) {
        MappedRange mappedRange = segments.myRanges[token];
        if (mappedRange != null && mappedRange.mapper == this) return mappedRange;
        token--;
      }

      return null;
    }

    private void removeMapping(@NotNull MappedRange mapping) {
      RangeMarker rangeMarker = mapping.range;
      if (rangeMarker.isValid()) {
        int start = rangeMarker.getStartOffset();
        int end = rangeMarker.getEndOffset();
        assert doc == rangeMarker.getDocument();
        doc.deleteString(start - mySeparator.length(), end);
        rangeMarker.dispose();
      }
    }
  }

  private static class MappedRange {
    private RangeMarker range;
    private final Mapper mapper;
    private final IElementType outerToken;

    MappedRange(@NotNull Mapper mapper, @NotNull RangeMarker range, @NotNull IElementType outerToken) {
      this.mapper = mapper;
      this.range = range;
      this.outerToken = outerToken;
      assert mapper.doc == range.getDocument();
    }

    @Override
    public @NonNls String toString() {
      return "MappedRange{range=" + range + ", outerToken=" + outerToken + '}';
    }
  }

  @Override
  public void setColorScheme(@NotNull EditorColorsScheme scheme) {
    super.setColorScheme(scheme);

    for (MappedRange mapping : getMappingSegments().myRanges) {
      Mapper mapper = mapping == null ? null : mapping.mapper;
      if (mapper != null) {
        mapper.resetCachedTextAttributes();
      }
    }
  }

  @Override
  protected boolean hasAdditionalData(int segmentIndex) {
    return getMappingSegments().myRanges[segmentIndex] != null;
  }

  private final class LayeredHighlighterIteratorImpl implements LayeredHighlighterIterator {
    private final HighlighterIterator myBaseIterator;
    private HighlighterIterator myLayerIterator;
    private int myLayerStartOffset;
    private Mapper myCurrentMapper;

    private LayeredHighlighterIteratorImpl(int offset) {
      myBaseIterator = createBaseIterator(offset);
      if (!myBaseIterator.atEnd()) {
        int shift = offset - myBaseIterator.getStart();
        initLayer(shift);
      }
    }

    private void initLayer(int shiftInToken) {
      if (myBaseIterator.atEnd()) {
        myLayerIterator = null;
        myCurrentMapper = null;
        return;
      }

      MappedRange mapping = getMappingSegments().myRanges[((HighlighterIteratorImpl)myBaseIterator).currentIndex()];
      if (mapping != null) {
        myCurrentMapper = mapping.mapper;
        myLayerIterator = myCurrentMapper.createIterator(mapping, shiftInToken);
        myLayerStartOffset = myBaseIterator.getStart() - mapping.range.getStartOffset();
      }
      else {
        myCurrentMapper = null;
        myLayerIterator = null;
      }
    }

    @Override
    public TextAttributes getTextAttributes() {
      if (myCurrentMapper != null) {
        return myCurrentMapper.getAttributes(getTokenType());
      }

      return myBaseIterator.getTextAttributes();
    }

    @Override
    public TextAttributesKey @NotNull [] getTextAttributesKeys() {
      if (myCurrentMapper != null) {
        return myCurrentMapper.getAttributesKeys(getTokenType());
      }

      return myBaseIterator.getTextAttributesKeys();
    }

    @Override
    public @NotNull SyntaxHighlighter getActiveSyntaxHighlighter() {
      if (myCurrentMapper != null) {
        return myCurrentMapper.mySyntaxHighlighter;
      }

      return getSyntaxHighlighter();
    }

    @Override
    public int getStart() {
      if (myLayerIterator != null) {
        return myLayerIterator.getStart() + myLayerStartOffset;
      }
      return myBaseIterator.getStart();
    }

    @Override
    public int getEnd() {
      if (myLayerIterator != null) {
        return myLayerIterator.getEnd() + myLayerStartOffset;
      }
      return myBaseIterator.getEnd();
    }

    @Override
    public IElementType getTokenType() {
      return myLayerIterator != null ? myLayerIterator.getTokenType() : myBaseIterator.getTokenType();
    }

    @Override
    public void advance() {
      if (myLayerIterator != null) {
        myLayerIterator.advance();
        if (!myLayerIterator.atEnd()) return;
      }
      myBaseIterator.advance();
      initLayer(0);
    }

    @Override
    public void retreat() {
      if (myLayerIterator != null) {
        myLayerIterator.retreat();
        if (!myLayerIterator.atEnd()) return;
      }

      myBaseIterator.retreat();
      initLayer(myBaseIterator.atEnd() ? 0 : myBaseIterator.getEnd() - myBaseIterator.getStart() - 1);
    }

    @Override
    public boolean atEnd() {
      return myBaseIterator.atEnd();
    }

    @Override
    public Document getDocument() {
      return myBaseIterator.getDocument();
    }
  }

  private static MappedRange @NotNull [] reallocateArray(MappedRange @NotNull [] array, int index) {
    if (index < array.length) return array;
    return ArrayUtil.realloc(array, SegmentArray.calcCapacity(array.length, index), MappedRange[]::new);
  }

  /**
   * The layered lexer editor highlighter can issue high volume of small document changes to its layers' highlighters.
   * Some changes might cause full re-lexing within the layer highlighter leading to huge
   * performance issues. LazyLexerEditorHighlighter caches and merges all the document updates and applies
   * them in a batch heavily improving performance in large documents.
   */
  private static class LazyLexerEditorHighlighter extends LexerEditorHighlighter {

    private boolean inUpdate;
    private List<DocumentUpdate> updates;

    LazyLexerEditorHighlighter(@NotNull SyntaxHighlighter highlighter, @NotNull EditorColorsScheme scheme) {
      super(highlighter, scheme);
    }

    public void beginUpdate() {
      inUpdate = true;
      updates = new SmartList<>();
    }

    public void finishUpdate() {
      inUpdate = false;
      if (updates.isEmpty()) {
        updates = null;
        return;
      }
      sortUpdates();
      mergeUpdates();
      Document document = updates.getFirst().document;
      int documentSize = document.getTextLength();
      int processedOffset = -1;
      for (DocumentUpdate event : updates) {
        if (event.offset + event.newLength < processedOffset) {
          continue;
        }
        processedOffset = super.incrementalUpdate(event.offset, event.oldLength, event.newLength, document);
        if (processedOffset >= documentSize) {
          break;
        }
      }
      updates = null;
    }

    @Override
    int incrementalUpdate(int eventOffset, int eventOldLength, int eventNewLength, @NotNull Document document) {
      if (inUpdate) {
        if (!mergeUpdate(updates, eventOffset, eventOldLength, eventNewLength)) {
          updates.add(new DocumentUpdate(eventOffset, eventOldLength, eventNewLength, document));
        }
        return -1;
      }
      return super.incrementalUpdate(eventOffset, eventOldLength, eventNewLength, document);
    }

    private static boolean mergeUpdate(@NotNull List<? extends DocumentUpdate> updates, int eventOffset, int eventOldLength, int eventNewLength) {
      if (updates.isEmpty()) return false;
      final int MERGE_MARGIN = 5;
      DocumentUpdate a = updates.getLast();
      if (eventOffset < a.offset) {
        // a not sorted update, ignore as it will be merged after sorting all updates
        return false;
      }
      if (a.offset == eventOffset) {
        if (a.newLength > eventOldLength) {
          a.newLength += eventNewLength - eventOldLength;
        } else {
          a.oldLength += eventOldLength - a.newLength;
          a.newLength = eventNewLength;
        }
      } else if (a.offset + a.newLength > eventOffset) {
        if (a.offset + a.newLength < eventOffset + eventOldLength) {
          a.oldLength = eventOldLength + eventOffset - (a.offset + a.oldLength);
        }
        a.newLength += eventNewLength - eventOldLength;
      } else if (a.offset + a.newLength + MERGE_MARGIN >= eventOffset) {
        int offsetDiff = eventOffset - a.offset - a.newLength;
        a.oldLength += offsetDiff + eventOldLength;
        a.newLength += offsetDiff + eventNewLength;
      }
      else {
        return false;
      }
      return true;
    }

    private void mergeUpdates() {
      List<DocumentUpdate> result = new ArrayList<>(updates.size());
      result.add(updates.getFirst());
      for (int i = 1; i < updates.size(); i++) {
        DocumentUpdate b = updates.get(i);
        if (!mergeUpdate(result, b.offset, b.oldLength, b.newLength)) {
          result.add(b);
        }
      }
      updates = result;
    }

    private void sortUpdates() {
      int sortedFrom = updates.size();
      // We need to sort updates using bubble sort, because each swap requires the offset update.
      // The updates are merged and mostly sorted, so the complexity is expected to be close to O(3*n).
      while (sortedFrom != 0) {
        int lastSortedIndex = 0;
        for (int i = 1; i < sortedFrom; i++) {
          DocumentUpdate a = updates.get(i - 1);
          DocumentUpdate b = updates.get(i);
          if (a.offset > b.offset) {
            if (a.offset < b.offset + b.oldLength) {
              int delta = b.offset + b.oldLength - a.offset;
              a.offset = b.offset;
              a.oldLength -= Math.min(0, delta);
              a.newLength -= Math.min(0, delta);
            }
            else {
              a.offset += b.newLength - b.oldLength;
            }
            updates.set(i - 1, b);
            updates.set(i, a);
            lastSortedIndex = i;
          }
        }
        sortedFrom = lastSortedIndex;
      }
    }

    private static class DocumentUpdate {
      int offset;
      int oldLength;
      int newLength;
      final Document document;

      DocumentUpdate(int offset, int oldLength, int newLength, Document document) {
        this.offset = offset;
        this.oldLength = oldLength;
        this.newLength = newLength;
        this.document = document;
      }

      @Override
      public String toString() {
        return "update at " + offset + ": " + oldLength + " => " + newLength;
      }
    }
  }

  @Override
  public @NonNls String toString() {
    return getClass().getName() + ": '" + getLexedText().toString() + "'";
  }
}

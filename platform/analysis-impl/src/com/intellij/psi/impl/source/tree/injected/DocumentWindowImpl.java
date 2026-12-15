// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package com.intellij.psi.impl.source.tree.injected;

import com.intellij.injected.editor.DocumentWindow;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.editor.LogicalPosition;
import com.intellij.openapi.editor.RangeMarker;
import com.intellij.openapi.editor.event.DocumentListener;
import com.intellij.openapi.editor.ex.DocumentEx;
import com.intellij.openapi.editor.ex.EditReadOnlyListener;
import com.intellij.openapi.editor.ex.LineIterator;
import com.intellij.openapi.editor.ex.RangeMarkerEx;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.ModificationTracker;
import com.intellij.openapi.util.Pair;
import com.intellij.openapi.util.ProperTextRange;
import com.intellij.openapi.util.Segment;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.util.UserDataHolderBase;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiLanguageInjectionHost;
import com.intellij.psi.SmartPsiElementPointer;
import com.intellij.psi.impl.PsiManagerEx;
import com.intellij.psi.util.CachedValue;
import com.intellij.psi.util.CachedValueProvider;
import com.intellij.psi.util.CachedValuesManager;
import com.intellij.psi.util.ReadActionCache;
import com.intellij.util.IncorrectOperationException;
import com.intellij.util.ObjectUtils;
import com.intellij.util.Processor;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.text.ImmutableCharSequence;
import com.intellij.util.text.StringOperation;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.beans.PropertyChangeListener;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

@ApiStatus.Internal
public final class DocumentWindowImpl extends UserDataHolderBase implements Disposable, DocumentWindow, DocumentEx {
  private static final Logger LOG = Logger.getInstance(DocumentWindowImpl.class);
  private final DocumentEx myDelegate;
  private final boolean myOneLine;
  private Place myShreds; // guarded by myLock
  private CachedValue<Boolean> myShredsValidity; // guarded by myLock, checks the shreds of myShreds
  private final int myPrefixLineCount;
  private final int mySuffixLineCount;
  private final Object myLock = new Object();

  private volatile CachedText myCachedText;

  DocumentWindowImpl(@NotNull DocumentEx delegate, @NotNull Place shreds) {
    myDelegate = delegate;
    myOneLine = ContainerUtil.and(shreds, s->((ShredImpl)s).isOneLine());
    synchronized (myLock) {
      myShreds = shreds;
      myShredsValidity = createShredsValidity(shreds, delegate);
    }
    myPrefixLineCount = Math.max(1, 1 + StringUtil.countNewLines(shreds.getFirst().getPrefix()));
    mySuffixLineCount = Math.max(1, 1 + StringUtil.countNewLines(shreds.getLast().getSuffix()));
  }

  @Nullable("null means we were unable to calculate")
  @ApiStatus.Internal
  public LogicalPosition hostToInjectedInVirtualSpace(@NotNull LogicalPosition hPos) {
    // beware the virtual space
    int hLineStartOffset = hPos.line >= myDelegate.getLineCount() ? myDelegate.getTextLength() : myDelegate.getLineStartOffset(hPos.line);
    int iLineStartOffset = hostToInjected(hLineStartOffset);
    int iLine = getLineNumber(iLineStartOffset);

    synchronized (myLock) {
      for (int i = myShreds.size() - 1; i >= 0; i--) {
        PsiLanguageInjectionHost.Shred shred = myShreds.get(i);
        if (!shred.isValid()) continue;
        Segment hostRangeMarker = shred.getHostRangeMarker();
        if (hostRangeMarker == null) continue;
        int hShredEndOffset = hostRangeMarker.getEndOffset();
        int hShredStartOffset = hostRangeMarker.getStartOffset();

        int hShredStartLine = myDelegate.getLineNumber(hShredStartOffset);
        int hShredEndLine = myDelegate.getLineNumber(hShredEndOffset);

        if (hShredStartLine <= hPos.line && hPos.line <= hShredEndLine) {
          int hColumnOfShredEnd = hShredEndOffset - hLineStartOffset;
          int iColumnOfShredEnd = hostToInjected(hShredEndOffset) - iLineStartOffset;
          int iColumn = iColumnOfShredEnd + hPos.column - hColumnOfShredEnd;
          return new LogicalPosition(iLine, iColumn);
        }
      }
    }

    return null;
  }

  private record CachedText(@NotNull String text, long modificationStamp) {
  }


  @Override
  public int getLineCount() {
    return 1 + StringUtil.countNewLines(getText());
  }

  @Override
  public int getLineStartOffset(int line) {
    LOG.assertTrue(line >= 0, line);
    if (line == 0) return 0;
    String hostText = myDelegate.getText();

    int[] pos = new int[2]; // pos[0] = curLine; pos[1] == offset;
    synchronized (myLock) {
      for (PsiLanguageInjectionHost.Shred shred : myShreds) {
        Segment hostRange = shred.getHostRangeMarker();
        if (hostRange == null) continue;

        int found = countNewLinesIn(shred.getPrefix(), pos, line);
        if (found != -1) return found;

        CharSequence text = hostText.subSequence(hostRange.getStartOffset(), hostRange.getEndOffset());
        found = countNewLinesIn(text, pos, line);
        if (found != -1) return found;

        found = countNewLinesIn(shred.getSuffix(), pos, line);
        if (found != -1) return found;
      }
    }

    return pos[1];
  }

  // returns startOffset found, or -1 if need to continue searching
  private static int countNewLinesIn(CharSequence text, int[] pos, int line) {
    int offsetInside = 0;
    for (int i = StringUtil.indexOf(text, '\n'); i != -1; i = StringUtil.indexOf(text,'\n', offsetInside)) {
      int curLine = ++pos[0];
      int lineLength = i + 1 - offsetInside;
      int offset = pos[1] += lineLength;
      offsetInside += lineLength;
      if (curLine == line) return offset;
    }
    pos[1] += text.length() - offsetInside;
    return -1;
  }

  @Override
  public int getLineEndOffset(int line) {
    LOG.assertTrue(line >= 0, line);
    if (line == getLineCount() - 1) return getTextLength(); // end >= start assertion fix for last line
    int startOffsetOfNextLine = getLineStartOffset(line + 1);
    return startOffsetOfNextLine == 0 || getText().charAt(startOffsetOfNextLine - 1) != '\n' ? startOffsetOfNextLine : startOffsetOfNextLine - 1;
  }

  @Override
  public @NotNull String getText() {
    CachedText cachedText = myCachedText;
    long modificationStamp = getModificationStamp();

    if (cachedText == null || cachedText.modificationStamp() != modificationStamp) {
      synchronized (myLock) {
        myCachedText = cachedText = new CachedText(calcText(), modificationStamp);
      }
    }

    return cachedText.text();
  }

  private @NotNull String calcText() {
    StringBuilder text = new StringBuilder();
    CharSequence hostText = myDelegate.getCharsSequence();
    synchronized (myLock) {
      for (PsiLanguageInjectionHost.Shred shred : myShreds) {
        Segment hostRange = shred.getHostRangeMarker();
        if (hostRange != null) {
          text.append(shred.getPrefix());
          text.append(hostText, hostRange.getStartOffset(), hostRange.getEndOffset());
          text.append(shred.getSuffix());
        }
      }
    }
    return text.toString();
  }

  @Override
  public @NotNull CharSequence getImmutableCharSequence() {
    return ImmutableCharSequence.asImmutable(getText());
  }

  @Override
  public int getTextLength() {
    int length = 0;
    synchronized (myLock) {
      for (PsiLanguageInjectionHost.Shred shred : myShreds) {
        Segment hostRange = shred.getHostRangeMarker();
        if (hostRange == null) continue;
        length += shred.getPrefix().length();
        length += hostRange.getEndOffset() - hostRange.getStartOffset();
        length += shred.getSuffix().length();
      }
    }
    return length;
  }

  @Override
  public int getLineNumber(int offset) {
    int lineNumber = 0;
    // replacing with getImmutableCharSequence leads to regression, IJPL-249359
    String hostText = myDelegate.getText();
    synchronized (myLock) {
      for (PsiLanguageInjectionHost.Shred shred : myShreds) {
        String prefix = shred.getPrefix();
        String suffix = shred.getSuffix();
        lineNumber += StringUtil.getLineBreakCount(prefix.substring(0, Math.min(offset, prefix.length())));
        if (offset < prefix.length()) {
          return lineNumber;
        }
        offset -= prefix.length();

        Segment currentRange = shred.getHostRangeMarker();
        if (currentRange == null) continue;
        int rangeLength = currentRange.getEndOffset() - currentRange.getStartOffset();
        CharSequence rangeText = hostText.subSequence(currentRange.getStartOffset(), currentRange.getEndOffset());

        lineNumber += StringUtil.getLineBreakCount(rangeText.subSequence(0, Math.min(offset, rangeLength)));
        if (offset < rangeLength) {
          return lineNumber;
        }
        offset -= rangeLength;

        lineNumber += StringUtil.getLineBreakCount(suffix.substring(0, Math.min(offset, suffix.length())));
        if (offset < suffix.length()) {
          return lineNumber;
        }

        offset -= suffix.length();
      }
    }
    lineNumber = getLineCount() - 1;
    return Math.max(lineNumber, 0);
  }

  @Override
  public TextRange getHostRange(int hostOffset) {
    synchronized (myLock) {
      for (PsiLanguageInjectionHost.Shred shred : myShreds) {
        Segment currentRange = shred.getHostRangeMarker();
        if (currentRange == null) continue;
        TextRange textRange = ProperTextRange.create(currentRange);
        if (textRange.grown(1).contains(hostOffset)) return textRange;
      }
    }
    return null;
  }

  @Override
  public void insertString(int offset, @NotNull CharSequence s) {
    assert intersectWithEditable(new TextRange(offset, offset)) != null;
    if (isOneLine()) {
      s = StringUtil.replace(s.toString(), "\n", "");
    }
    myDelegate.insertString(injectedToHost(offset), s);
  }

  @Override
  public void deleteString(int startOffset, int endOffset) {
    assert intersectWithEditable(new TextRange(startOffset, startOffset)) != null;
    assert intersectWithEditable(new TextRange(endOffset, endOffset)) != null;

    List<TextRange> hostRangesToDelete;
    synchronized (myLock) {
      hostRangesToDelete = new ArrayList<>(myShreds.size());

      int offset = startOffset;
      int curRangeStart = 0;
      for (PsiLanguageInjectionHost.Shred shred : myShreds) {
        curRangeStart += shred.getPrefix().length();
        if (offset < curRangeStart) offset = curRangeStart;
        if (offset >= endOffset) break;
        Segment hostRange = shred.getHostRangeMarker();
        if (hostRange == null) continue;
        int hostRangeLength = hostRange.getEndOffset() - hostRange.getStartOffset();
        TextRange range = TextRange.from(curRangeStart, hostRangeLength);
        if (range.contains(offset)) {
          TextRange rangeToDelete = new TextRange(offset, Math.min(range.getEndOffset(), endOffset));
          hostRangesToDelete.add(rangeToDelete.shiftRight(hostRange.getStartOffset() - curRangeStart));
          offset = rangeToDelete.getEndOffset();
        }
        curRangeStart += hostRangeLength;
        curRangeStart += shred.getSuffix().length();
      }
    }

    int delta = 0;
    for (TextRange hostRangeToDelete : hostRangesToDelete) {
      myDelegate.deleteString(hostRangeToDelete.getStartOffset() + delta, hostRangeToDelete.getEndOffset() + delta);
      delta -= hostRangeToDelete.getLength();
    }
  }

  @Override
  public @Unmodifiable @NotNull Collection<@NotNull StringOperation> prepareReplaceString(int startOffset, int endOffset, @NotNull CharSequence s) {
    if (isOneLine()) {
      s = StringUtil.replace(s.toString(), "\n", "");
    }

    CharSequence chars = getCharsSequence();
    CharSequence toDelete = chars.subSequence(startOffset, endOffset);

    int prefixLength = StringUtil.commonPrefixLength(s, toDelete);
    int suffixLength = StringUtil.commonSuffixLength(toDelete.subSequence(prefixLength, toDelete.length()), s.subSequence(prefixLength, s.length()));
    startOffset += prefixLength;
    endOffset -= suffixLength;
    s = s.subSequence(prefixLength, s.length() - suffixLength);

    return doPrepareReplaceString(startOffset, endOffset, s);
  }

  private @Unmodifiable @NotNull Collection<@NotNull StringOperation> doPrepareReplaceString(int startOffset, int endOffset, CharSequence s) {
    assert intersectWithEditable(new TextRange(startOffset, startOffset)) != null;
    assert intersectWithEditable(new TextRange(endOffset, endOffset)) != null;

    List<Pair<TextRange,CharSequence>> hostRangesToModify;
    synchronized (myLock) {
      hostRangesToModify = new ArrayList<>(myShreds.size());

      int offset = startOffset;
      int curRangeStart = 0;
      for (int i = 0; i < myShreds.size(); i++) {
        PsiLanguageInjectionHost.Shred shred = myShreds.get(i);
        curRangeStart += shred.getPrefix().length();
        if (offset < curRangeStart) offset = curRangeStart;
        Segment hostRange = shred.getHostRangeMarker();
        if (hostRange == null) continue;
        int hostRangeLength = hostRange.getEndOffset() - hostRange.getStartOffset();
        TextRange range = TextRange.from(curRangeStart, hostRangeLength);
        if (range.contains(offset) || range.getEndOffset() == offset/* in case of inserting at the end*/) {
          TextRange rangeToModify = new TextRange(offset, Math.min(range.getEndOffset(), endOffset));
          TextRange hostRangeToModify = rangeToModify.shiftRight(hostRange.getStartOffset() - curRangeStart);
          CharSequence toReplace = i == myShreds.size() - 1 || range.getEndOffset() + shred.getSuffix().length() >= endOffset
                                   ? s : s.subSequence(0, Math.min(hostRangeToModify.getLength(), s.length()));
          s = toReplace == s ? "" : s.subSequence(toReplace.length(), s.length());
          hostRangesToModify.add(Pair.create(hostRangeToModify, toReplace));
          offset = rangeToModify.getEndOffset();
        }
        curRangeStart += hostRangeLength;
        curRangeStart += shred.getSuffix().length();
        if (curRangeStart > endOffset) break;
      }
    }

    return ContainerUtil.map(hostRangesToModify, pair -> StringOperation.replace(pair.getFirst(), pair.getSecond()));
  }

  @Override
  public void replaceString(int startOffset, int endOffset, @NotNull CharSequence s) {
    Collection<StringOperation> operations = prepareReplaceString(startOffset, endOffset, s);
    int delta = 0;
    for (StringOperation stringOperation : operations) {
      TextRange hostRange = stringOperation.getRange();
      CharSequence replace = stringOperation.getReplacement();

      myDelegate.replaceString(hostRange.getStartOffset() + delta, hostRange.getEndOffset() + delta, replace);
      delta -= hostRange.getLength() - replace.length();
    }
  }

  @Override
  public boolean isWritable() {
    return myDelegate.isWritable();
  }

  @Override
  public long getModificationStamp() {
    return isValid() ? myDelegate.getModificationStamp() : -1;
  }

  @Override
  public int getModificationSequence() {
    return myDelegate.getModificationSequence();
  }

  @Override
  public void fireReadOnlyModificationAttempt() {
    myDelegate.fireReadOnlyModificationAttempt();
  }

  @Override
  public void addDocumentListener(@NotNull DocumentListener listener) {
    myDelegate.addDocumentListener(listener);
  }

  @Override
  public void addDocumentListener(@NotNull DocumentListener listener, @NotNull Disposable parentDisposable) {
    myDelegate.addDocumentListener(listener, parentDisposable);
  }

  @Override
  public void removeDocumentListener(@NotNull DocumentListener listener) {
    myDelegate.removeDocumentListener(listener);
  }

  @Override
  public @NotNull RangeMarker createRangeMarker(int startOffset, int endOffset, boolean surviveOnExternalChange) {
    return new RangeMarkerWindow(this, startOffset, endOffset, surviveOnExternalChange);
  }

  @Override
  public void addPropertyChangeListener(@NotNull PropertyChangeListener listener) {
    myDelegate.addPropertyChangeListener(listener);
  }

  @Override
  public void removePropertyChangeListener(@NotNull PropertyChangeListener listener) {
    myDelegate.removePropertyChangeListener(listener);
  }

  @Override
  public void setReadOnly(boolean isReadOnly) {
    myDelegate.setReadOnly(isReadOnly);
  }

  @Override
  public @NotNull RangeMarker createGuardedBlock(int startOffset, int endOffset) {
    ProperTextRange hostRange = injectedToHost(new ProperTextRange(startOffset, endOffset));
    return myDelegate.createGuardedBlock(hostRange.getStartOffset(), hostRange.getEndOffset());
  }

  @Override
  public void removeGuardedBlock(@NotNull RangeMarker block) {
    myDelegate.removeGuardedBlock(block);
  }

  @Override
  public RangeMarker getRangeGuard(int startOffset, int endOffset) {
    ProperTextRange injRange = new ProperTextRange(startOffset, endOffset);
    // include prefixes/suffixes in guarded ranges - they can't be edited
    TextRange editable = ObjectUtils.notNull(intersectWithEditable(injRange), TextRange.EMPTY_RANGE);
    if (!injRange.equals(editable)) {
      ProperTextRange guarded = injRange.cutOut(editable.shiftLeft(editable.getStartOffset() - injRange.getStartOffset()));
      return createRangeMarker(guarded);
    }

    ProperTextRange hostRange = injectedToHost(injRange);
    return myDelegate.getRangeGuard(hostRange.getStartOffset(), hostRange.getEndOffset());
  }

  @Override
  public void startGuardedBlockChecking() {
    myDelegate.startGuardedBlockChecking();
  }

  @Override
  public void stopGuardedBlockChecking() {
    myDelegate.stopGuardedBlockChecking();
  }

  @Override
  public void setCyclicBufferSize(int bufferSize) {
    myDelegate.setCyclicBufferSize(bufferSize);
  }

  @Override
  public void setText(@NotNull CharSequence text) {
    synchronized (myLock) {
      LOG.assertTrue(text.toString().startsWith(myShreds.get(0).getPrefix()));
      LOG.assertTrue(text.toString().endsWith(myShreds.get(myShreds.size() - 1).getSuffix()));
      if (isOneLine()) {
        text = StringUtil.replace(text.toString(), "\n", "");
      }
      String[] changes = calculateMinEditSequence(text.toString());
      assert changes.length == myShreds.size();
      for (int i = 0; i < changes.length; i++) {
        String change = changes[i];
        if (change != null) {
          Segment hostRange = myShreds.get(i).getHostRangeMarker();
          if (hostRange == null) continue;
          myDelegate.replaceString(hostRange.getStartOffset(), hostRange.getEndOffset(), change);
        }
      }
    }
  }

  @Override
  public boolean isLineModified(int line) {
    return myDelegate.isLineModified(injectedToHostLine(line));
  }

  @Override
  public Segment @NotNull [] getHostRanges() {
    synchronized (myLock) {
      List<Segment> markers = new ArrayList<>(myShreds.size());
      for (PsiLanguageInjectionHost.Shred shred : myShreds) {
        Segment hostMarker = shred.getHostRangeMarker();
        if (hostMarker != null) {
          markers.add(hostMarker);
        }
      }
      return markers.isEmpty() ? Segment.EMPTY_ARRAY : markers.toArray(Segment.EMPTY_ARRAY);
    }
  }

  @Override
  public @NotNull RangeMarker createRangeMarker(@NotNull TextRange textRange) {
    ProperTextRange properTextRange = new ProperTextRange(textRange);
    return createRangeMarker(properTextRange.getStartOffset(), properTextRange.getEndOffset());
  }

  @Override
  public void setStripTrailingSpacesEnabled(boolean isEnabled) {
    myDelegate.setStripTrailingSpacesEnabled(isEnabled);
  }

  @Override
  public int getLineSeparatorLength(int line) {
    return myDelegate.getLineSeparatorLength(injectedToHostLine(line));
  }

  @Override
  public @NotNull LineIterator createLineIterator() {
    return myDelegate.createLineIterator();
  }

  @Override
  public void setModificationStamp(long modificationStamp) {
    myDelegate.setModificationStamp(modificationStamp);
  }

  @Override
  public void addEditReadOnlyListener(@NotNull EditReadOnlyListener listener) {
    myDelegate.addEditReadOnlyListener(listener);
  }

  @Override
  public void removeEditReadOnlyListener(@NotNull EditReadOnlyListener listener) {
    myDelegate.removeEditReadOnlyListener(listener);
  }

  @Override
  public void replaceText(@NotNull CharSequence chars, long newModificationStamp) {
    setText(chars);
    myDelegate.setModificationStamp(newModificationStamp);
  }

  @Override
  public void suppressGuardedExceptions() {
    myDelegate.suppressGuardedExceptions();
  }

  @Override
  public void unSuppressGuardedExceptions() {
    myDelegate.unSuppressGuardedExceptions();
  }

  @Override
  public boolean isInEventsHandling() {
    return myDelegate.isInEventsHandling();
  }

  @Override
  public boolean removeRangeMarker(@NotNull RangeMarkerEx rangeMarker) {
    return myDelegate.removeRangeMarker(((RangeMarkerWindow)rangeMarker).getDelegate());
  }

  @Override
  public void registerRangeMarker(@NotNull RangeMarkerEx rangeMarker,
                                  int start,
                                  int end,
                                  boolean greedyToLeft,
                                  boolean greedyToRight,
                                  int layer) {
    throw new IllegalStateException();
  }

  @Override
  public @NotNull DocumentEx getDelegate() {
    return myDelegate;
  }

  @Override
  public int hostToInjected(int hostOffset) {
    synchronized (myLock) {
      Segment hostRangeMarker = myShreds.get(0).getHostRangeMarker();
      if (hostRangeMarker == null || hostOffset < hostRangeMarker.getStartOffset()) return myShreds.get(0).getPrefix().length();
      int offset = 0;
      for (int i = 0; i < myShreds.size(); i++) {
        offset += myShreds.get(i).getPrefix().length();
        Segment currentRange = myShreds.get(i).getHostRangeMarker();
        if (currentRange == null) continue;
        Segment nextRange = i == myShreds.size() - 1 ? null : myShreds.get(i + 1).getHostRangeMarker();
        if (nextRange == null || hostOffset < nextRange.getStartOffset()) {
          if (hostOffset >= currentRange.getEndOffset()) hostOffset = currentRange.getEndOffset();
          return offset + hostOffset - currentRange.getStartOffset();
        }
        offset += currentRange.getEndOffset() - currentRange.getStartOffset();
        offset += myShreds.get(i).getSuffix().length();
      }
      return getTextLength() - myShreds.get(myShreds.size() - 1).getSuffix().length();
    }
  }

  @Override
  public int injectedToHost(int offset) {
    int offsetInLeftFragment = injectedToHost(offset, true, false);
    int offsetInRightFragment = injectedToHost(offset, false, false);
    if (offsetInLeftFragment == offsetInRightFragment) return offsetInLeftFragment;

    // heuristics: return offset closest to the caret
    Editor editor = EditorFactory.getInstance().editors(getDelegate()).findFirst().orElse(null);
    if (editor != null) {
      editor = InjectedLanguageEditorUtil.getTopLevelEditor(editor);
      int caret = editor.getCaretModel().getOffset();
      return Math.abs(caret - offsetInLeftFragment) < Math.abs(caret - offsetInRightFragment) ? offsetInLeftFragment : offsetInRightFragment;
    }
    return offsetInLeftFragment;
  }

  /**
   * @param minHostOffset if {@code true} minimum host offset corresponding to given injected offset is returned, otherwise maximum related
   *                      host offset is returned
   */
  public int injectedToHost(int injectedOffset, boolean minHostOffset) {
    return injectedToHost(injectedOffset, minHostOffset, true);
  }

  private int injectedToHost(int offset, boolean preferLeftFragment, boolean skipEmptyShreds) {
    synchronized (myLock) {
      if (offset < myShreds.get(0).getPrefix().length()) {
        Segment hostRangeMarker = myShreds.get(0).getHostRangeMarker();
        return hostRangeMarker == null ? 0 : hostRangeMarker.getStartOffset();
      }
      int prevEnd = 0;
      //noinspection ForLoopReplaceableByForEach
      for (int i = 0; i < myShreds.size(); i++) {
        PsiLanguageInjectionHost.Shred shred = myShreds.get(i);
        Segment currentRange = shred.getHostRangeMarker();
        if (currentRange == null) continue;
        int currentStart = currentRange.getStartOffset();
        int currentEnd = currentRange.getEndOffset();
        if (skipEmptyShreds && !preferLeftFragment &&
            currentStart == currentEnd && shred.getPrefix().isEmpty() && shred.getSuffix().isEmpty()) {
          continue;
        }
        offset -= shred.getPrefix().length();
        if (offset < 0) {
          return preferLeftFragment ? prevEnd : currentStart - 1;
        }
        if (offset == 0) {
          return currentStart;
        }
        int length = currentEnd - currentStart;
        if (offset < length || offset == length && preferLeftFragment) {
          return currentStart + offset;
        }
        offset -= length;
        offset -= shred.getSuffix().length();
        prevEnd = currentEnd;
      }
      Segment hostRangeMarker = myShreds.get(myShreds.size() - 1).getHostRangeMarker();
      return hostRangeMarker == null ? 0 : hostRangeMarker.getEndOffset();
    }
  }

  @Override
  public @NotNull ProperTextRange injectedToHost(@NotNull TextRange injected) {
    int start = injectedToHost(injected.getStartOffset(), false, true);
    ProperTextRange fixedTextRange = getFixedTextRange(start);
    if (fixedTextRange != null) {
      return fixedTextRange;
    }
    int end = injectedToHost(injected.getEndOffset(), true, true);
    if (end < start) {
      end = Math.max(start, injectedToHost(injected.getEndOffset(), false, true));
    }
    return new ProperTextRange(start, end);
  }

  private @Nullable("null means invalid") ProperTextRange getFixedTextRange(int startOffset) {
    ProperTextRange fixedTextRange;
    TextRange textRange = getHostRange(startOffset);
    if (textRange == null) {
      // todo[cdr] check this fix. prefix/suffix code annotation case
      textRange = findNearestTextRange(startOffset);
      if (textRange == null) return null;
      boolean isBefore = startOffset < textRange.getStartOffset();
      fixedTextRange = new ProperTextRange(isBefore ? textRange.getStartOffset() - 1 : textRange.getEndOffset(),
                                     isBefore ? textRange.getStartOffset() : textRange.getEndOffset() + 1);
    }
    else {
      fixedTextRange = null;
    }
    return fixedTextRange;
  }

  private @Nullable("null means invalid") TextRange findNearestTextRange(int startOffset) {
    TextRange textRange = null;
    for (Segment marker : getHostRanges()) {
      TextRange curRange = ProperTextRange.create(marker);
      if (curRange.getStartOffset() > startOffset && textRange != null) break;
      textRange = curRange;
    }
    return textRange;
  }


  @Override
  public int injectedToHostLine(int line) {
    if (line < myPrefixLineCount) {
      synchronized (myLock) {
        Segment hostRangeMarker = myShreds.getFirst().getHostRangeMarker();
        return hostRangeMarker == null ? 0 : myDelegate.getLineNumber(hostRangeMarker.getStartOffset());
      }
    }
    int lineCount = getLineCount();
    if (line > lineCount - mySuffixLineCount) {
      return lineCount;
    }
    int offset = getLineStartOffset(line);
    int hostOffset = injectedToHost(offset);

    return myDelegate.getLineNumber(hostOffset);
  }

  @Override
  public boolean containsRange(int hostStart, int hostEnd) {
    synchronized (myLock) {
      ProperTextRange query = new ProperTextRange(hostStart, hostEnd);
      for (PsiLanguageInjectionHost.Shred shred : myShreds) {
        Segment hostRange = shred.getHostRangeMarker();
        if (hostRange == null) continue;
        TextRange textRange = ProperTextRange.create(hostRange);
        if (textRange.contains(query)) return true;
      }
      return false;
    }
  }

  private @Nullable TextRange intersectWithEditable(@NotNull TextRange rangeToEdit) {
    int startOffset = -1;
    int endOffset = -1;
    synchronized (myLock) {
      int offset = 0;
      for (PsiLanguageInjectionHost.Shred shred : myShreds) {
        Segment hostRange = shred.getHostRangeMarker();
        if (hostRange == null) continue;
        offset += shred.getPrefix().length();
        int length = hostRange.getEndOffset() - hostRange.getStartOffset();
        TextRange intersection = new ProperTextRange(offset, offset + length).intersection(rangeToEdit);
        if (intersection != null) {
          if (startOffset == -1) {
            startOffset = intersection.getStartOffset();
          }
          endOffset = intersection.getEndOffset();
        }
        offset += length;
        offset += shred.getSuffix().length();
      }
    }
    if (startOffset == -1) return null;
    return new ProperTextRange(startOffset, endOffset);
  }

  // minimum sequence of text replacement operations for each host range
  // result[i] == null means no change
  // result[i] == "" means delete
  // result[i] == string means replace
  String @NotNull [] calculateMinEditSequence(String newText) {
    synchronized (myLock) {
      String[] result = new String[myShreds.size()];
      String hostText = myDelegate.getText();
      calculateMinEditSequence(hostText, newText, result, 0, result.length - 1);
      for (int i = 0; i < result.length; i++) {
        String change = result[i];
        if (change == null) continue;
        String prefix = myShreds.get(i).getPrefix();
        String suffix = myShreds.get(i).getSuffix();
        if (!change.startsWith(prefix) || !change.endsWith(suffix)) {
          throw new IncorrectOperationException(
            "The change edits the prefix or the suffix of an injected fragment, which is not in the host text. " +
            "Change: '" + change + "', prefix: '" + prefix + "', suffix: '" + suffix + "'");
        }
        result[i] = StringUtil.trimEnd(StringUtil.trimStart(change, prefix), suffix);
      }
      return result;
    }
  }

  private String getRangeText(@NotNull String hostText, int hostNum) {
    synchronized (myLock) {
      PsiLanguageInjectionHost.Shred shred = myShreds.get(hostNum);
      Segment hostRangeMarker = shred.getHostRangeMarker();
      return shred.getPrefix() +
             (hostRangeMarker == null ? "" : hostText.substring(hostRangeMarker.getStartOffset(), hostRangeMarker.getEndOffset())) +
             shred.getSuffix();
    }
  }
  private void calculateMinEditSequence(String hostText, String newText, String[] result, int i, int j) {
    synchronized (myLock) {
      String rangeText1 = getRangeText(hostText, i);
      if (i == j) {
        result[i] = rangeText1.equals(newText) ? null : newText;
        return;
      }
      if (StringUtil.startsWith(newText, rangeText1)) {
        result[i] = null;  //no change
        calculateMinEditSequence(hostText, newText.substring(rangeText1.length()), result, i+1, j);
        return;
      }
      String rangeText2 = getRangeText(hostText, j);
      if (StringUtil.endsWith(newText, rangeText2)) {
        result[j] = null;  //no change
        calculateMinEditSequence(hostText, newText.substring(0, newText.length() - rangeText2.length()), result, i, j-1);
        return;
      }
      if (i+1 == j) {
        String suffix = myShreds.get(i).getSuffix();
        String prefix = myShreds.get(j).getPrefix();
        String separator = suffix + prefix;
        if (!separator.isEmpty()) {
          int sep = newText.indexOf(separator);
          if (sep == -1) {
            throw new IncorrectOperationException(
              "The change edits the suffix and the prefix between two shreds of an injected fragment, which are not in the host text. " +
              "Change: '" + newText + "', separator: '" + separator + "'");
          }
          result[i] = newText.substring(0, sep + suffix.length());
          result[j] = newText.substring(sep + suffix.length());
          return;
        }
        String commonPrefix = StringUtil.commonPrefix(rangeText1, newText);
        result[i] = commonPrefix;
        result[j] = newText.substring(commonPrefix.length());
        return;
      }
      String middleText = getRangeText(hostText, i + 1);
      int m = newText.indexOf(middleText);
      if (m != -1) {
        result[i] = newText.substring(0, m);
        result[i+1] = null;
        calculateMinEditSequence(hostText, newText.substring(m+middleText.length()), result, i + 2, j);
        return;
      }
      middleText = getRangeText(hostText, j - 1);
      m = newText.lastIndexOf(middleText);
      if (m != -1) {
        result[j] = newText.substring(m+middleText.length());
        result[j-1] = null;
        calculateMinEditSequence(hostText, newText.substring(0, m), result, i, j-2);
        return;
      }
      result[i] = "";
      result[j] = "";
      calculateMinEditSequence(hostText, newText, result, i+1, j-1);
    }
  }

  @Override
  public boolean areRangesEqual(@NotNull DocumentWindow other) {
    DocumentWindowImpl window = (DocumentWindowImpl)other;
    Place shreds = getShreds();
    Place otherShreds = window.getShreds();
    if (shreds.size() != otherShreds.size()) return false;
    for (int i = 0; i < shreds.size(); i++) {
      PsiLanguageInjectionHost.Shred shred = shreds.get(i);
      PsiLanguageInjectionHost.Shred otherShred = otherShreds.get(i);
      if (!shred.getPrefix().equals(otherShred.getPrefix())) return false;
      if (!shred.getSuffix().equals(otherShred.getSuffix())) return false;

      Segment hostRange = shred.getHostRangeMarker();
      Segment otherRange = otherShred.getHostRangeMarker();
      if (hostRange == null || otherRange == null || !TextRange.areSegmentsEqual(hostRange, otherRange)) return false;
    }
    return true;
  }

  @Override
  public boolean isValid() {
    Place shreds;
    CachedValue<Boolean> shredsValidity;
    synchronized (myLock) {
      shreds = myShreds; // assumption: myShreds list is immutable
      shredsValidity = myShredsValidity;
    }
    return ReadActionCache.getInstance().allowInWriteAction(() -> {
      // can grab PsiLock in SmartPsiPointer.restore()
      if (!shredsValidity.getValue()) return false;
      Project project = shreds.getHostPointer().getProject();
      if (project.isDisposed()) return false;
      VirtualFile virtualFile = FileDocumentManager.getInstance().getFile(this);
      return virtualFile != null && PsiManagerEx.getInstanceEx(project).getFileManager().findCachedViewProvider(virtualFile) != null;
    });
  }

  /**
   * Checks every shred of {@code shreds}.
   * Keeps a positive result until the host file or {@code hostDocument} changes.
   * A change of {@code hostDocument} can make a host range marker invalid before the commit.
   * Keeps no negative result, because a host pointer can find no element during the commit of the host document.
   */
  private static @NotNull CachedValue<Boolean> createShredsValidity(@NotNull Place shreds, @NotNull Document hostDocument) {
    SmartPsiElementPointer<PsiLanguageInjectionHost> hostPointer = shreds.getHostPointer();
    return CachedValuesManager.getManager(hostPointer.getProject()).createCachedValue(() -> {
      PsiFile hostFile = hostPointer.getContainingFile();
      if (hostFile == null || !shreds.isValid()) return CachedValueProvider.Result.create(false, ModificationTracker.EVER_CHANGED);
      return CachedValueProvider.Result.create(true, hostFile, hostDocument);
    }, false);
  }

  @Override
  public boolean equals(Object o) {
    return o instanceof DocumentWindowImpl window && myDelegate.equals(window.getDelegate()) && areRangesEqual(window);
  }

  @Override
  public int hashCode() {
    synchronized (myLock) {
      Segment hostRangeMarker = myShreds.get(0).getHostRangeMarker();
      return hostRangeMarker == null ? -1 : hostRangeMarker.getStartOffset();
    }
  }

  @Override
  public boolean isOneLine() {
    return myOneLine;
  }

  boolean hasSameLineMetadata(@NotNull DocumentWindowImpl other) {
    return myOneLine == other.myOneLine &&
           myPrefixLineCount == other.myPrefixLineCount &&
           mySuffixLineCount == other.mySuffixLineCount;
  }

  @Override
  public void dispose() {
    synchronized (myLock) {
      myShreds.dispose();
    }
  }

  void setShreds(@NotNull Place shreds) {
    synchronized (myLock) {
      myShreds.dispose();
      myShreds = shreds;
      myShredsValidity = createShredsValidity(shreds, myDelegate);
    }
  }

  void clearCachedText() {
    myCachedText = null;
  }

  @NotNull
  Place getShreds() {
    synchronized (myLock) {
      return myShreds;
    }
  }

  //todo convert injected RMs to host
  @Override
  public boolean processRangeMarkers(@NotNull Processor<? super RangeMarker> processor) {
    return myDelegate.processRangeMarkers(processor);
  }

  @Override
  public boolean processRangeMarkersOverlappingWith(int start, int end, @NotNull Processor<? super RangeMarker> processor) {
    return myDelegate.processRangeMarkersOverlappingWith(start, end, processor);
  }

  @Override
  public String toString() {
    return "DocumentWindow (delegate="+getDelegate()+")";
  }
}

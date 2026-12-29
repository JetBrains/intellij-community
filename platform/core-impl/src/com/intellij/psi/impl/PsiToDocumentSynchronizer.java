// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package com.intellij.psi.impl;

import com.intellij.injected.editor.DocumentWindow;
import com.intellij.lang.ASTNode;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.ex.DocumentEx;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.Pair;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.pom.core.impl.PomModelImpl;
import com.intellij.pom.tree.events.impl.ChangeInfoImpl;
import com.intellij.pom.tree.events.impl.TreeChangeEventImpl;
import com.intellij.pom.tree.events.impl.TreeChangeImpl;
import com.intellij.psi.ExternalChangeActionUtil;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiTreeChangeEvent;
import com.intellij.psi.impl.source.DummyHolder;
import com.intellij.psi.impl.source.tree.ForeignLeafPsiElement;
import com.intellij.psi.impl.source.tree.mvcc.InternalPsiVersioning;
import com.intellij.psi.util.PsiUtilCore;
import com.intellij.util.ExceptionUtil;
import com.intellij.util.messages.MessageBus;
import com.intellij.util.text.CharArrayUtil;
import com.intellij.util.text.ImmutableCharSequence;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;

import java.util.Collections;
import java.util.Comparator;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

public class PsiToDocumentSynchronizer {
  private static final Logger LOG = Logger.getInstance(PsiToDocumentSynchronizer.class);
  private static final Key<Boolean> PSI_DOCUMENT_ATOMIC_ACTION = Key.create("PSI_DOCUMENT_ATOMIC_ACTION");

  private final PsiDocumentManagerEx myPsiDocumentManager;
  private final MessageBus myBus;
  private final Map<Document, Pair<DocumentChangeTransaction, Integer>> myTransactionsMap = new ConcurrentHashMap<>();
  private final Map<Document, Pair<DocumentChangeTransaction, Integer>> myTransactionsMapForExclusiveModification = new ConcurrentHashMap<>();

  private volatile Document mySyncDocument;

  PsiToDocumentSynchronizer(@NotNull PsiDocumentManagerEx psiDocumentManager, @NotNull MessageBus bus) {
    myPsiDocumentManager = psiDocumentManager;
    myBus = bus;
    myBus.connect(psiDocumentManager)
      .subscribe(PsiDocumentTransactionListenerBackgroundable.TOPIC, new PsiDocumentTransactionListenerBackgroundableAdapter(bus));
  }

  public @Nullable DocumentChangeTransaction getTransaction(@NotNull Document document) {
    Pair<DocumentChangeTransaction, Integer> pair = getTransactionsMap().get(document);
    return Pair.getFirst(pair);
  }

  // todo: once the proper split of document gets merged, we need to unify remove the duplicating map, and instead have only a single map from a lower-level document
  private Map<Document, Pair<DocumentChangeTransaction, Integer>> getTransactionsMap() {
    return InternalPsiVersioning.isInForkedTimeline() ? myTransactionsMapForExclusiveModification : myTransactionsMap;
  }

  public boolean isInSynchronization(@NotNull Document document) {
    return mySyncDocument == document;
  }

  @TestOnly
  void cleanupForNextTest() {
    myTransactionsMap.clear();
    myTransactionsMapForExclusiveModification.clear();
    mySyncDocument = null;
  }

  @FunctionalInterface
  private interface DocSyncAction {
    void syncDocument(@NotNull Document document, @NotNull PsiTreeChangeEventImpl event);
  }

  private void checkPsiModificationAllowed(@NotNull PsiTreeChangeEvent event) {
    if (!toProcessPsiEvent()) return;
    PsiFile psiFile = event.getFile();
    if (!(psiFile instanceof PsiFileEx) || !((PsiFileEx)psiFile).isContentsLoaded()) return;

    Document document = myPsiDocumentManager.getCachedDocument(psiFile);
    if (document != null && myPsiDocumentManager.isUncommited(document)) {
      throw new IllegalStateException("Attempt to modify PSI for non-committed Document!");
    }
  }

  private DocumentEx getCachedDocument(PsiFile psiFile, boolean force) {
    DocumentEx document = (DocumentEx)FileDocumentManager.getInstance().getCachedDocument(psiFile.getViewProvider().getVirtualFile());
    if (document == null || document instanceof DocumentWindow || !force && getTransaction(document) == null) {
      return null;
    }
    return document;
  }

  private void doSync(@NotNull PsiTreeChangeEvent event, @NotNull DocSyncAction syncAction) {
    if (!toProcessPsiEvent()) return;
    PsiFile psiFile = event.getFile();
    if (!(psiFile instanceof PsiFileEx) || !((PsiFileEx)psiFile).isContentsLoaded()) return;

    DocumentEx document = getCachedDocument(psiFile, true);
    if (document == null) return;

    performAtomically(psiFile, () -> syncAction.syncDocument(document, (PsiTreeChangeEventImpl)event));

    boolean insideTransaction = getTransactionsMap().containsKey(document);
    if (!insideTransaction) {
      document.setModificationStamp(psiFile.getViewProvider().getModificationStamp());
    }
  }

  static boolean isInsideAtomicChange(@NotNull PsiFile file) {
    return file.getUserData(PSI_DOCUMENT_ATOMIC_ACTION) == Boolean.TRUE;
  }

  public static void performAtomically(@NotNull PsiFile file, @NotNull Runnable runnable) {
    PsiUtilCore.ensureValid(file);
    assert !isInsideAtomicChange(file);
    file.putUserData(PSI_DOCUMENT_ATOMIC_ACTION, Boolean.TRUE);

    try {
      runnable.run();
    }
    finally {
      file.putUserData(PSI_DOCUMENT_ATOMIC_ACTION, null);
    }
  }

  private volatile boolean myIgnorePsiEvents;
  public void setIgnorePsiEvents(boolean ignorePsiEvents) {
    myIgnorePsiEvents = ignorePsiEvents;
  }

  public boolean isIgnorePsiEvents() {
    return myIgnorePsiEvents;
  }

  public boolean toProcessPsiEvent() {
    return !myIgnorePsiEvents && !myPsiDocumentManager.isCommitInProgress() && !ExternalChangeActionUtil.isExternalChangeInProgress();
  }

  @TestOnly
  public void replaceString(@NotNull Document document, int startOffset, int endOffset, @NotNull String s) {
    DocumentChangeTransaction documentChangeTransaction = getTransaction(document);
    if(documentChangeTransaction != null) {
      documentChangeTransaction.replace(startOffset, endOffset - startOffset, s, null);
    }
  }

  @TestOnly
  public void insertString(@NotNull Document document, int offset, @NotNull String s) {
    DocumentChangeTransaction documentChangeTransaction = getTransaction(document);
    if(documentChangeTransaction != null){
      documentChangeTransaction.replace(offset, 0, s, null);
    }
  }

  private final static class PsiDocumentTransactionListenerBackgroundableAdapter implements PsiDocumentTransactionListenerBackgroundable {
    private final MessageBus bus;

    private PsiDocumentTransactionListenerBackgroundableAdapter(MessageBus bus) {
      this.bus = bus;
    }

    @Override
    public void transactionStarted(@NotNull Document document, @NotNull PsiFile psiFile) {
      PsiManagerImpl.runWriteActionOnEdtRegardlessOfCurrentThread(() -> {
        bus.syncPublisher(PsiDocumentTransactionListener.TOPIC).transactionStarted(document, psiFile);
      });
    }

    @Override
    public void transactionCompleted(@NotNull Document document, @NotNull PsiFile psiFile) {
      PsiManagerImpl.runWriteActionOnEdtRegardlessOfCurrentThread(() -> {
        bus.syncPublisher(PsiDocumentTransactionListener.TOPIC).transactionCompleted(document, psiFile);
      });
    }
  }

  public void startTransaction(@NotNull Project project, @NotNull Document doc, @NotNull PsiFile scope) {
    LOG.assertTrue(!project.isDisposed());
    Pair<DocumentChangeTransaction, Integer> pair = getTransactionsMap().get(doc);
    Pair<DocumentChangeTransaction, Integer> prev = pair;
    if (pair == null) {
      PsiFile psiFile = scope.getContainingFile();
      pair = new Pair<>(new DocumentChangeTransaction(doc, psiFile), 0);
      if (PomModelImpl.shouldFirePhysicalPsiEvents(psiFile)) {
        myBus.syncPublisher(PsiDocumentTransactionListenerBackgroundable.TOPIC).transactionStarted(doc, psiFile);
      }
    }
    else {
      pair = new Pair<>(pair.getFirst(), pair.getSecond().intValue() + 1);
    }
    LOG.assertTrue(getTransactionsMap().put(doc, pair) == prev);
  }

  public boolean commitTransaction(@NotNull Document document){
    DocumentChangeTransaction documentChangeTransaction = removeTransaction(document);
    if(documentChangeTransaction == null) return false;
    PsiFile changeScope = documentChangeTransaction.myChangeScope;
    try {
      mySyncDocument = document;

      PsiTreeChangeEventImpl fakeEvent = new PsiTreeChangeEventImpl(changeScope.getManager());
      fakeEvent.setParent(changeScope);
      fakeEvent.setFile(changeScope);
      checkPsiModificationAllowed(fakeEvent);
      doSync(fakeEvent, (document1, event) -> doCommitTransaction(document1, documentChangeTransaction));
      if (PomModelImpl.shouldFirePhysicalPsiEvents(changeScope)) {
        myBus.syncPublisher(PsiDocumentTransactionListenerBackgroundable.TOPIC).transactionCompleted(document, changeScope);
      }
    }
    catch (Throwable e) {
      myPsiDocumentManager.forceReload(changeScope.getViewProvider().getVirtualFile(), Collections.singletonList(changeScope.getViewProvider()));
      //noinspection ConstantConditions
      ExceptionUtil.rethrowAllAsUnchecked(e);
    }
    finally {
      mySyncDocument = null;
    }
    return true;
  }

  private static void doCommitTransaction(@NotNull Document document, @NotNull DocumentChangeTransaction documentChangeTransaction) {
    DocumentEx ex = (DocumentEx) document;
    ex.suppressGuardedExceptions();
    try {
      boolean isReadOnly = !document.isWritable();
      ex.setReadOnly(false);

      for (Map.Entry<TextRange, CharSequence> entry : documentChangeTransaction.myAffectedFragments.toMap().descendingMap().entrySet()) {
        ex.replaceString(entry.getKey().getStartOffset(), entry.getKey().getEndOffset(), entry.getValue());
      }

      ex.setReadOnly(isReadOnly);
    }
    finally {
      ex.unSuppressGuardedExceptions();
    }
  }

  private @Nullable DocumentChangeTransaction removeTransaction(@NotNull Document doc) {
    Pair<DocumentChangeTransaction, Integer> pair = getTransactionsMap().get(doc);
    if(pair == null) return null;
    int nestedCount = pair.getSecond().intValue();
    if(nestedCount > 0){
      pair = Pair.create(pair.getFirst(), nestedCount - 1);
      getTransactionsMap().put(doc, pair);
      return null;
    }
    getTransactionsMap().remove(doc);
    return pair.getFirst();
  }

  public boolean isDocumentAffectedByTransactions(@NotNull Document document) {
    return getTransactionsMap().containsKey(document);
  }

  @ApiStatus.Internal
  public void processEvents(@NotNull TreeChangeEventImpl changeSet, @NotNull PsiFile file) {
    if (file instanceof DummyHolder || !toProcessPsiEvent()) return;

    Document document = getCachedDocument(file, false);
    DocumentChangeTransaction transaction = document == null ? null : getTransaction(document);
    if (transaction == null) return;

    for (TreeChangeImpl change : changeSet.getSortedChanges()) {
      int parentStart = change.getChangedParent().getStartOffset();
      for (ASTNode child : change.getAffectedChildren()) {
        ChangeInfoImpl info = change.getChangeByChild(child);
        ASTNode newChild = info.getNewChild();
        PsiElement newPsi = newChild == null ? null : newChild.getPsi();
        if (!(newPsi instanceof ForeignLeafPsiElement)) {
          transaction.replace(info.getOffsetInParent() + parentStart, info.getOldLength(), newChild == null ? "" : newChild.getText(), newPsi);
        }
      }
    }
  }

  public static class DocumentChangeTransaction{
    private final AffectedFragments myAffectedFragments = new AffectedFragments();
    private final @NotNull PsiFile myChangeScope;
    private @NotNull ImmutableCharSequence myPsiText;

    DocumentChangeTransaction(@NotNull Document doc, @NotNull PsiFile scope) {
      myChangeScope = scope;
      myPsiText = CharArrayUtil.createImmutableCharSequence(doc.getImmutableCharSequence());
    }

    @TestOnly
    public @NotNull Map<TextRange, CharSequence> getAffectedFragments() {
      return myAffectedFragments.toMap();
    }

    void replace(int psiStart, int length, @NotNull String replace, @Nullable PsiElement replacement) {
      // calculating fragment
      // minimize replace
      int start = 0;
      int end = start + length;

      CharSequence chars = myPsiText.subSequence(psiStart, psiStart + length);
      if (StringUtil.equals(chars, replace)) return;

      int newStartInReplace = 0;
      int replaceLength = replace.length();
      while (newStartInReplace < replaceLength && start < end && replace.charAt(newStartInReplace) == chars.charAt(start)) {
        start++;
        newStartInReplace++;
      }

      int newEndInReplace = replaceLength;
      while (start < end && newStartInReplace < newEndInReplace && replace.charAt(newEndInReplace - 1) == chars.charAt(end - 1)) {
        newEndInReplace--;
        end--;
      }

      // increase the changed range to start and end on PSI token boundaries
      // this will help to survive smart pointers with the same boundaries
      if (replacement != null && (newStartInReplace > 0 || newEndInReplace < replaceLength)) {
        PsiElement startLeaf = replacement.findElementAt(newStartInReplace);
        PsiElement endLeaf = replacement.findElementAt(newEndInReplace - 1);
        if (startLeaf != null && endLeaf != null) {
          int leafStart = startLeaf.getTextRange().getStartOffset() - replacement.getTextRange().getStartOffset();
          int leafEnd = endLeaf.getTextRange().getEndOffset() - replacement.getTextRange().getStartOffset();
          start += leafStart - newStartInReplace;
          end += leafEnd - newEndInReplace;
          newStartInReplace = leafStart;
          newEndInReplace = leafEnd;
        }
      }

      // optimization: when delete fragment from the middle of the text, prefer split at the line boundaries
      if (newStartInReplace == newEndInReplace && start > 0 && start < end && StringUtil.indexOf(chars, '\n', start, end) != -1) {
        // try to align to the line boundaries
        while (start > 0 &&
               newStartInReplace > 0 &&
               chars.charAt(start - 1) == chars.charAt(end - 1) &&
               chars.charAt(end - 1) != '\n'
          ) {
          start--;
          end--;
          newStartInReplace--;
          newEndInReplace--;
        }
      }

      start += psiStart;
      end += psiStart;

      updateFragments(start, end, replace.substring(newStartInReplace, newEndInReplace));
    }

    private void updateFragments(int start, int end, @NotNull String replace) {
      int docStart = myAffectedFragments.psiToDocumentOffset(start);
      int docEnd = myAffectedFragments.psiToDocumentOffset(end);

      TextRange startRange = myAffectedFragments.findFragment(docStart);
      TextRange endRange = myAffectedFragments.findFragment(docEnd);

      myPsiText = myPsiText.replace(start, end, replace);

      TextRange newFragment = new TextRange(startRange != null ? startRange.getStartOffset() : docStart,
                                            endRange != null ? endRange.getEndOffset() : docEnd);
      CharSequence newReplacement = myPsiText.subSequence(myAffectedFragments.documentToPsiOffset(newFragment.getStartOffset(), false),
                                                          myAffectedFragments.documentToPsiOffset(newFragment.getEndOffset(), true) + replace.length() - (end - start));

      myAffectedFragments.replace(newFragment, newReplacement);
    }
  }

  /**
   * The affected fragments of a {@link DocumentChangeTransaction}: document ranges with their new text.
   * Two fragments never touch: a new fragment grows over each fragment that contains its start or its end offset.
   * <p>
   * The fragments are a treap ordered by the start offset, and each node keeps the sum of the length deltas of its subtree.
   * So each method takes O(log N) expected time, and a transaction with N changes does not take O(N^2) time.
   */
  private static final class AffectedFragments {
    private @Nullable Node myRoot;

    private static final class Node {
      final @NotNull TextRange range;
      final @NotNull CharSequence replacement;
      final int priority = ThreadLocalRandom.current().nextInt();
      @Nullable Node left;
      @Nullable Node right;
      int deltaSum;

      Node(@NotNull TextRange range, @NotNull CharSequence replacement) {
        this.range = range;
        this.replacement = replacement;
        deltaSum = delta();
      }

      int delta() {
        return replacement.length() - range.getLength();
      }

      void update() {
        deltaSum = deltaSum(left) + delta() + deltaSum(right);
      }
    }

    private static int deltaSum(@Nullable Node node) {
      return node == null ? 0 : node.deltaSum;
    }

    int psiToDocumentOffset(int psiOffset) {
      // the PSI end offsets of the fragments grow with their start offsets,
      // so the descent finds the first fragment that does not end before psiOffset in PSI
      Node found = null;
      int deltaBeforeFound = 0;
      int deltaBefore = 0;
      for (Node node = myRoot; node != null; ) {
        int deltaBeforeNode = deltaBefore + deltaSum(node.left);
        if (node.range.getStartOffset() + deltaBeforeNode + node.replacement.length() < psiOffset) {
          deltaBefore = deltaBeforeNode + node.delta();
          node = node.right;
        }
        else {
          found = node;
          deltaBeforeFound = deltaBeforeNode;
          node = node.left;
        }
      }
      if (found == null) {
        return psiOffset - deltaBefore;
      }
      // for offsets inside replaced ranges, return the starts of the original affected fragments in document
      return Math.min(found.range.getStartOffset(), psiOffset - deltaBeforeFound);
    }

    int documentToPsiOffset(int docOffset, boolean greedyRight) {
      Node floor = floor(docOffset);
      if (floor == null) {
        return docOffset;
      }
      TextRange range = floor.range;
      int deltaBefore = deltaBefore(range.getStartOffset());
      // for offsets inside affected fragments, return either start or end of the updated range
      if (range.containsOffset(docOffset)) {
        return range.getStartOffset() + deltaBefore + (greedyRight ? floor.replacement.length() : 0);
      }
      return docOffset + deltaBefore + floor.delta();
    }

    @Nullable TextRange findFragment(int docOffset) {
      Node floor = floor(docOffset);
      return floor != null && floor.range.containsOffset(docOffset) ? floor.range : null;
    }

    /**
     * Removes each fragment that intersects {@code range}, and adds {@code range} with {@code replacement}.
     * The caller makes {@code range} cover each fragment that intersects it, so these are the fragments that start in {@code range}.
     */
    void replace(@NotNull TextRange range, @NotNull CharSequence replacement) {
      Pair<Node, Node> beforeAndRest = split(myRoot, range.getStartOffset());
      Pair<Node, Node> insideAndAfter = split(beforeAndRest.second, range.getEndOffset() + 1);
      myRoot = merge(merge(beforeAndRest.first, new Node(range, replacement)), insideAndAfter.second);
    }

    @NotNull TreeMap<TextRange, CharSequence> toMap() {
      TreeMap<TextRange, CharSequence> map = new TreeMap<>(Comparator.comparingInt(TextRange::getStartOffset));
      addTo(myRoot, map);
      return map;
    }

    private static void addTo(@Nullable Node node, @NotNull Map<TextRange, CharSequence> map) {
      if (node == null) return;
      addTo(node.left, map);
      map.put(node.range, node.replacement);
      addTo(node.right, map);
    }

    /** The fragment with the greatest start offset at or before {@code docOffset}. */
    private @Nullable Node floor(int docOffset) {
      Node result = null;
      for (Node node = myRoot; node != null; ) {
        if (node.range.getStartOffset() <= docOffset) {
          result = node;
          node = node.right;
        }
        else {
          node = node.left;
        }
      }
      return result;
    }

    /** The sum of the length deltas of the fragments that start before {@code docOffset}. */
    private int deltaBefore(int docOffset) {
      int sum = 0;
      for (Node node = myRoot; node != null; ) {
        if (node.range.getStartOffset() < docOffset) {
          sum += deltaSum(node.left) + node.delta();
          node = node.right;
        }
        else {
          node = node.left;
        }
      }
      return sum;
    }

    /** Splits the nodes into the ones that start before {@code docOffset} and the others. */
    private static @NotNull Pair<Node, Node> split(@Nullable Node node, int docOffset) {
      if (node == null) {
        return Pair.empty();
      }
      if (node.range.getStartOffset() < docOffset) {
        Pair<Node, Node> split = split(node.right, docOffset);
        node.right = split.first;
        node.update();
        return Pair.create(node, split.second);
      }
      Pair<Node, Node> split = split(node.left, docOffset);
      node.left = split.second;
      node.update();
      return Pair.create(split.first, node);
    }

    /** Merges two trees; each node of {@code left} starts before each node of {@code right}. */
    private static @Nullable Node merge(@Nullable Node left, @Nullable Node right) {
      if (left == null) return right;
      if (right == null) return left;
      if (left.priority > right.priority) {
        left.right = merge(left.right, right);
        left.update();
        return left;
      }
      right.left = merge(left, right.left);
      right.update();
      return right;
    }
  }
}

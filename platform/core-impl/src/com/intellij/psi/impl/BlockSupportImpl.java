// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package com.intellij.psi.impl;

import com.intellij.lang.ASTNode;
import com.intellij.lang.FileASTNode;
import com.intellij.lang.Language;
import com.intellij.openapi.application.Application;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ex.ApplicationManagerEx;
import com.intellij.openapi.diagnostic.Attachment;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.fileTypes.FileType;
import com.intellij.openapi.fileTypes.PlainTextLanguage;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.Pair;
import com.intellij.openapi.util.Ref;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileUtil;
import com.intellij.psi.FileViewProvider;
import com.intellij.psi.PsiCodeFragment;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiManager;
import com.intellij.psi.SingleRootFileViewProvider;
import com.intellij.psi.impl.source.DummyHolder;
import com.intellij.psi.impl.source.DummyHolderFactory;
import com.intellij.psi.impl.source.PsiFileImpl;
import com.intellij.psi.impl.source.tree.ASTChildRangeStructure;
import com.intellij.psi.impl.source.tree.ASTShallowComparator;
import com.intellij.psi.impl.source.tree.ASTStructure;
import com.intellij.psi.impl.source.tree.CompositeElement;
import com.intellij.psi.impl.source.tree.FileElement;
import com.intellij.psi.impl.source.tree.RecursiveTreeElementWalkingVisitor;
import com.intellij.psi.impl.source.tree.SharedImplUtil;
import com.intellij.psi.impl.source.tree.TreeElement;
import com.intellij.psi.impl.source.tree.TreeUtil;
import com.intellij.psi.impl.source.tree.mvcc.InternalPsiVersioning;
import com.intellij.psi.templateLanguages.ITemplateDataElementType;
import com.intellij.psi.text.BlockSupport;
import com.intellij.psi.tree.CustomLanguageASTComparator;
import com.intellij.psi.tree.ICustomParsingType;
import com.intellij.psi.tree.IElementType;
import com.intellij.psi.tree.ILazyParseableElementType;
import com.intellij.psi.tree.IReparseableChildrenElementType;
import com.intellij.psi.tree.IReparseableElementTypeBase;
import com.intellij.psi.tree.IReparseableLeafElementType;
import com.intellij.psi.tree.OuterLanguageElementType;
import com.intellij.psi.util.PsiUtilCore;
import com.intellij.psi.util.PsiVersioningService;
import com.intellij.testFramework.LightVirtualFile;
import com.intellij.util.CharTable;
import com.intellij.util.IncorrectOperationException;
import com.intellij.util.diff.DiffTree;
import com.intellij.util.diff.DiffTreeChangeBuilder;
import com.intellij.util.diff.FlyweightCapableTreeStructure;
import com.intellij.util.diff.ShallowNodeComparator;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.VisibleForTesting;

import java.util.List;

@ApiStatus.Internal
public final class BlockSupportImpl extends BlockSupport {
  private static final Logger LOG = Logger.getInstance(BlockSupportImpl.class);

  /** The file that a copy of a full reparse parses the new text of. */
  private static final Key<PsiFile> REPARSED_FILE = Key.create("REPARSED_FILE");

  /**
   * Returns the file that holds {@link #TREE_DEPTH_LIMIT_EXCEEDED} for a tree that a builder parses in {@code file}.
   * For the copy of a full reparse, this is the reparsed file. For each other file, this is the file itself.
   * {@link PsiFile#getOriginalFile()} does not fit: for the copy of a non-physical copy, it gives the physical file.
   */
  public static @NotNull PsiFile getDepthMarkFile(@NotNull PsiFile file) {
    PsiFile reparsedFile = file.getUserData(REPARSED_FILE);
    return reparsedFile != null ? reparsedFile : file;
  }

  @Override
  public void reparseRange(@NotNull PsiFile file,
                           int startOffset,
                           int endOffset,
                           @NotNull CharSequence newText) throws IncorrectOperationException {
    LOG.assertTrue(file.isValid());
    PsiFileImpl psiFile = (PsiFileImpl)file;
    Document document = psiFile.getViewProvider().getDocument();
    assert document != null;
    document.replaceString(startOffset, endOffset, newText);
    PsiDocumentManager.getInstance(psiFile.getProject()).commitDocument(document);
  }

  @Override
  public @NotNull DiffLog reparseRange(@NotNull PsiFile file,
                                       @NotNull FileASTNode oldFileNode,
                                       @NotNull TextRange changedPsiRange,
                                       @NotNull CharSequence newFileText,
                                       @NotNull ProgressIndicator indicator,
                                       @NotNull CharSequence lastCommittedText) {
    return reparse(file, oldFileNode, changedPsiRange, newFileText, indicator, lastCommittedText).log;
  }

  /** The old text range that the new root of a range reparse replaces, see {@link #getReplacedOldRange}. */
  private static final Key<TextRange> REPLACED_OLD_RANGE = Key.create("BlockSupportImpl.REPLACED_OLD_RANGE");

  /**
   * Returns the old text range that {@code newRoot} of a {@link ReparseResult} replaces.
   * A node reparse and a full reparse replace the whole {@code oldRoot}.
   * A range reparse replaces only the children of {@code oldRoot} from the first child of the range to the last one.
   * Then {@code newRoot} holds only the new children of the range.
   */
  @ApiStatus.Internal
  public static @NotNull TextRange getReplacedOldRange(@NotNull ASTNode oldRoot, @NotNull ASTNode newRoot) {
    TextRange range = newRoot.getUserData(REPLACED_OLD_RANGE);
    return range != null ? range : oldRoot.getTextRange();
  }

  public static final class ReparseResult {
    public final @NotNull DiffLog log;
    public final @NotNull ASTNode oldRoot;
    public final @NotNull ASTNode newRoot;

    ReparseResult(@NotNull DiffLog log, @NotNull ASTNode oldRoot, @NotNull ASTNode newRoot) {
      this.log = log;
      this.oldRoot = oldRoot;
      this.newRoot = newRoot;
    }
  }

  // return diff log, old node to replace, new node (in dummy file)
  // MUST call .close() on the returned result
  @ApiStatus.Internal
  public static @NotNull ReparseResult reparse(
    @NotNull PsiFile file,
    @NotNull FileASTNode oldFileNode,
    @NotNull TextRange changedPsiRange,
    @NotNull CharSequence newFileText,
    @NotNull ProgressIndicator indicator,
    @NotNull CharSequence lastCommittedText) {
    PsiFileImpl fileImpl = (PsiFileImpl)file;

    NodeReparse.Replaced replaced = reparseIncrementally(fileImpl, oldFileNode, changedPsiRange, newFileText);
    if (replaced == null) {
      return makeFullParse(fileImpl, oldFileNode, newFileText, indicator, lastCommittedText);
    }
    ASTNode oldRoot = replaced.getOldNode();
    ASTNode newRoot = replaced.getNewNode();
    if (replaced instanceof NodeReparse.RangeReplaced) {
      NodeReparse.RangeReplaced range = (NodeReparse.RangeReplaced)replaced;
      LeafLookupKt.rememberLeafLookupHint(oldFileNode, range.getFirstOldChild());
      ASTNode last = range.getLastOldChild();
      newRoot.putUserData(REPLACED_OLD_RANGE, new TextRange(range.getFirstOldChild().getStartOffset(), last.getStartOffset() + last.getTextLength()));
      // The unit tests compare each range reparse with a full parse. Production replays a sample of them on a background thread.
      RangeReparseSampling sampling = RangeReparseVerifier.isEnabled() ? null : RangeReparseSampling.getInstance(fileImpl.getProject());
      if (sampling != null && lastCommittedText.length() == oldFileNode.getTextLength()) {
        sampling.sample(fileImpl, oldFileNode, lastCommittedText, newFileText, changedPsiRange, range);
      }
    }
    DiffLog diffLog = replaced instanceof NodeReparse.RangeReplaced
                      ? RangeReparseKt.mergeChildren(fileImpl, (NodeReparse.RangeReplaced)replaced, indicator, lastCommittedText)
                      : mergeTrees(fileImpl, oldRoot, newRoot, indicator, lastCommittedText);
    return new ReparseResult(diffLog, oldRoot, newRoot);
  }


  /**
   * Finds the deepest AST node that can be reparsed incrementally, tries reparsing it, and returns the old node and the new node.
   * The reparse has three layers: a leaf of {@link IReparseableLeafElementType}, a range of children of a node of
   * {@link IReparseableChildrenElementType}, and a whole node of {@link IReparseableElementTypeBase}.
   * At a node of {@link IReparseableChildrenElementType}, the range reparse comes before the node reparse of the same node.
   *
   * @param file            the PsiFile being reparsed with the new underlying AST
   * @param oldFileNode     the old AST node of the file
   * @param changedPsiRange the changed range in the file
   * @param newFileText     new file text
   *
   * @return the old reparseable node and the new replacement node, or {@code null} if reparse can't be done.
   *         A range reparse gives {@link NodeReparse.RangeReplaced}.
   */
  @ApiStatus.Internal
  @VisibleForTesting
  public static @Nullable NodeReparse.Replaced reparseIncrementally(@NotNull PsiFileImpl file,
                                                                     @NotNull FileASTNode oldFileNode,
                                                                     @NotNull TextRange changedPsiRange,
                                                                     @NotNull CharSequence newFileText) {
    return reparseIncrementally(file, oldFileNode, changedPsiRange, newFileText, true);
  }

  /**
   * {@link #reparseIncrementally(PsiFileImpl, FileASTNode, TextRange, CharSequence)} with a switch of the unit test oracle.
   * {@code verify} false skips the comparison of a range reparse with a full parse. The replay of a range reparse is that comparison, see {@link RangeReparseSampling}.
   */
  @ApiStatus.Internal
  public static @Nullable NodeReparse.Replaced reparseIncrementally(@NotNull PsiFileImpl file,
                                                                     @NotNull FileASTNode oldFileNode,
                                                                     @NotNull TextRange changedPsiRange,
                                                                     @NotNull CharSequence newFileText,
                                                                     boolean verify) {
    if (isTooDeep(file)) {
      return null;
    }

    Reparser reparser = new Reparser(file, oldFileNode, newFileText);
    RangeReparser rangeReparser = new RangeReparser(file, oldFileNode, newFileText, verify);

    boolean isTemplateFile = oldFileNode.getElementType() instanceof ITemplateDataElementType;

    int startOffset = Math.max(0, changedPsiRange.getStartOffset() - 1);
    int endOffset = Math.min(changedPsiRange.getEndOffset(), oldFileNode.getTextLength() - 1);
    ChangedLeaves changedLeaves = LeafLookupKt.findChangedLeaves(oldFileNode, startOffset, endOffset);
    ASTNode leafAtStart = changedLeaves.start;
    ASTNode leafAtEnd = changedLeaves.end;
    ASTNode node = leafAtStart != null && leafAtEnd != null ? TreeUtil.findCommonParent(leafAtStart, leafAtEnd) : oldFileNode;

    TextRange startLeafRange = leafAtStart == null ? null : leafAtStart.getTextRange();
    TextRange endLeafRange = leafAtEnd == null ? null : leafAtEnd.getTextRange();

    IElementType startLeafType = PsiUtilCore.getElementType(leafAtStart);
    if (startLeafType instanceof IReparseableLeafElementType &&
        startLeafRange.getEndOffset() == changedPsiRange.getEndOffset() &&
        (!isTemplateFile || startLeafType instanceof OuterLanguageElementType)) {
      NodeReparse reparseResult = reparser.reparseNode(leafAtStart);
      if (reparseResult instanceof NodeReparse.Replaced) {
        return (NodeReparse.Replaced)reparseResult;
      }
    }
    IElementType endLeafType = PsiUtilCore.getElementType(leafAtEnd);
    if (endLeafType instanceof IReparseableLeafElementType &&
        endLeafRange.getStartOffset() == changedPsiRange.getStartOffset() &&
        (!isTemplateFile || endLeafType instanceof OuterLanguageElementType)) {
      NodeReparse reparseResult = reparser.reparseNode(leafAtEnd);
      if (reparseResult instanceof NodeReparse.Replaced) {
        return (NodeReparse.Replaced)reparseResult;
      }
    }

    // The file node gets only the range reparse. Its node reparse is the full reparse of the caller.
    while (node != null) {
      if (isTemplateFile && !(PsiUtilCore.getElementType(node) instanceof OuterLanguageElementType)) {
        return null;
      }
      if (leafAtStart != null && leafAtEnd != null && node instanceof CompositeElement &&
          node.getElementType() instanceof IReparseableChildrenElementType) {
        IReparseableChildrenElementType childrenType = (IReparseableChildrenElementType)node.getElementType();
        NodeReparse rangeResult = rangeReparser.reparseChildren(node, childrenType, leafAtStart, leafAtEnd,
                                                                changedPsiRange.getStartOffset(), changedPsiRange.getEndOffset());
        if (rangeResult != null) {
          return rangeResult instanceof NodeReparse.Replaced ? (NodeReparse.Replaced)rangeResult : null;
        }
      }
      if (node instanceof FileElement) {
        break;
      }
      NodeReparse nodeResult = reparser.reparseNode(node);
      if (nodeResult != null) {
        return nodeResult instanceof NodeReparse.Replaced ? (NodeReparse.Replaced)nodeResult : null;
      }
      node = node.getTreeParent();
    }
    return null;
  }

  /**
   * Parses {@code newFileText} as a copy of {@code fileImpl} without PSI events.
   * The full reparse merges the result into the old tree, and the check of a range reparse compares a node with it.
   */
  static @NotNull ASTNode parseFileCopy(@NotNull PsiFileImpl fileImpl, @NotNull FileASTNode oldFileNode, @NotNull CharSequence newFileText) {
    FileViewProvider viewProvider = fileImpl.getViewProvider();
    viewProvider.getLanguages();
    VirtualFile virtualFile = viewProvider.getVirtualFile();
    FileType fileType = virtualFile.getFileType();
    String fileName = fileImpl.getName();
    LightVirtualFile lightFile = new LightVirtualFile(fileName, fileType, newFileText, virtualFile.getCharset(),
                                                      viewProvider.getModificationStamp());
    lightFile.setOriginalFile(virtualFile);

    FileViewProvider providerCopy = PsiVersioningService.createVersionedPsiElements(oldFileNode, () -> viewProvider.createCopy(lightFile));
    if (providerCopy.supportsSendingPsiEvents()) {
      throw new AssertionError("Copied view provider must not correspond to real file for reparse to deliver correct events: " + viewProvider);
    }
    providerCopy.getLanguages();
    SingleRootFileViewProvider.doNotCheckFileSizeLimit(lightFile); // optimization: do not convert file contents to bytes to determine if we should codeinsight it
    PsiFileImpl newFile = getFileCopy(fileImpl, providerCopy);

    newFile.setOriginalFile(fileImpl);
    newFile.putUserData(REPARSED_FILE, fileImpl);

    return PsiVersioningService.createVersionedPsiElements(oldFileNode, () -> newFile.getNode());
  }

  static void addToDummyHolder(@NotNull ASTNode chameleon,
                               @NotNull ASTNode context,
                               @NotNull PsiManager manager,
                               @NotNull CharTable charTable) {
    InternalPsiVersioning.runModificationOfVersionedPsi(() -> {
      DummyHolder holder = DummyHolderFactory.createHolder(manager, null, context.getPsi(), charTable);
      holder.getTreeElement().rawAddChildren((TreeElement)chameleon);
      return null;
    });
  }

  private static @Nullable ASTNode tryReparseNode(@NotNull IReparseableElementTypeBase reparseable,
                                                  @NotNull ASTNode node,
                                                  @NotNull CharSequence newTextStr,
                                                  @NotNull PsiManager manager,
                                                  @NotNull Language baseLanguage,
                                                  @NotNull CharTable charTable) {
    if (!reparseable.isReparseable(node, newTextStr, baseLanguage, manager.getProject())) {
      return null;
    }
    ASTNode chameleon;
    if (reparseable instanceof ICustomParsingType) {
      chameleon = ((ICustomParsingType)reparseable).parse(newTextStr, SharedImplUtil.findCharTableByTree(node));
    }
    else if (reparseable instanceof ILazyParseableElementType) {
      chameleon = ((ILazyParseableElementType)reparseable).createNode(newTextStr);
    }
    else {
      throw new AssertionError(reparseable.getClass() + " must either implement ICustomParsingType or extend ILazyParseableElementType");
    }
    if (chameleon == null) {
      return null;
    }
    addToDummyHolder(chameleon, node, manager, charTable);
    if (!reparseable.isValidReparse(node, chameleon)) {
      return null;
    }
    return chameleon;
  }

  @SuppressWarnings("unchecked")
  private static @Nullable ASTNode tryReparseLeaf(@NotNull IReparseableLeafElementType reparseable,
                                                  @NotNull ASTNode node,
                                                  @NotNull CharSequence newTextStr) {
    return reparseable.reparseLeaf(node, newTextStr);
  }

  static void reportInconsistentLength(PsiFile file, CharSequence newFileText, ASTNode node, int start, int end) {
    @NonNls String message = "Index out of bounds: type=" + node.getElementType() +
                             "; file=" + file +
                             "; file.class=" + file.getClass() +
                             "; start=" + start +
                             "; end=" + end +
                             "; length=" + node.getTextLength();
    String newTextBefore = newFileText.subSequence(0, start).toString();
    String oldTextBefore = file.getText().subSequence(0, start).toString();
    if (oldTextBefore.equals(newTextBefore)) {
      message += "; oldTextBefore==newTextBefore";
    }
    LOG.error(message,
              new Attachment(file.getName() + "_oldNodeText.txt", node.getText()),
              new Attachment(file.getName() + "_oldFileText.txt", file.getText()),
              new Attachment(file.getName() + "_newFileText.txt", newFileText.toString())
    );
  }

  // returns diff log, new file element
  static @NotNull ReparseResult makeFullParse(@NotNull PsiFileImpl fileImpl,
                                              @NotNull FileASTNode oldFileNode,
                                              @NotNull CharSequence newFileText,
                                              @NotNull ProgressIndicator indicator,
                                              @NotNull CharSequence lastCommittedText) {
    if (fileImpl instanceof PsiCodeFragment) {
      FileElement parent = fileImpl.getTreeElement();
      PsiElement context = fileImpl.getContext();
      DummyHolder dummyHolder = new DummyHolder(fileImpl.getManager(), context != null && context.isValid() ? context : null);
      FileElement holderElement = dummyHolder.getTreeElement();
      holderElement.rawAddChildren(fileImpl.createContentLeafElement(holderElement.getCharTable().intern(newFileText, 0, newFileText.length())));
      DiffLog diffLog = new DiffLog();
      diffLog.appendReplaceFileElement(parent, (FileElement)holderElement.getFirstChildNode());

      return new ReparseResult(diffLog, oldFileNode, holderElement);
    }
    FileViewProvider viewProvider = fileImpl.getViewProvider();
    ASTNode newFileElement = parseFileCopy(fileImpl, oldFileNode, newFileText);
    if (lastCommittedText.length() != oldFileNode.getTextLength()) {
      Document docCachedByFile = PsiDocumentManager.getInstance(fileImpl.getProject()).getCachedDocument(fileImpl);
      Document docByViewProvider = viewProvider.getDocument();
      throw new IncorrectOperationException(
        "Last committed text length: " + lastCommittedText.length() + ", " +
        "old file node length: " + oldFileNode.getTextLength() + ", " +
        "cached document by PsiFile: " + docCachedByFile + "@" + System.identityHashCode(docCachedByFile) + ", " +
        "document by view provider: " + docByViewProvider + "@" + System.identityHashCode(docByViewProvider) + ", " +
        "viewProvider: " + viewProvider);
    }
    DiffLog diffLog = mergeTrees(fileImpl, oldFileNode, newFileElement, indicator, lastCommittedText);

    return new ReparseResult(diffLog, oldFileNode, newFileElement);
  }

  public static @NotNull PsiFileImpl getFileCopy(@NotNull PsiFileImpl originalFile, @NotNull FileViewProvider providerCopy) {
    FileViewProvider viewProvider = originalFile.getViewProvider();
    Language language = originalFile.getLanguage();

    PsiFile file = providerCopy.getPsi(language);
    if (file != null && !(file instanceof PsiFileImpl)) {
      throw new RuntimeException("View provider " + viewProvider + " refused to provide PsiFileImpl for " + language + details(providerCopy, viewProvider) +" and returned this strange thing instead of PsiFileImpl: "+file +" ("+file.getClass()+")");
    }

    PsiFileImpl newFile = (PsiFileImpl)file;

    if (newFile == null && language == PlainTextLanguage.INSTANCE && originalFile == viewProvider.getPsi(viewProvider.getBaseLanguage())) {
      newFile = (PsiFileImpl)providerCopy.getPsi(providerCopy.getBaseLanguage());
    }

    if (newFile == null) {
      throw new RuntimeException("View provider " + viewProvider + " refused to parse text with " + language + details(providerCopy, viewProvider));
    }

    return newFile;
  }

  private static @NonNls String details(@NotNull FileViewProvider providerCopy, @NotNull FileViewProvider viewProvider) {
    return "; languages: " + viewProvider.getLanguages() +
           "; base: " + viewProvider.getBaseLanguage() +
           "; copy: " + providerCopy +
           "; copy.base: " + providerCopy.getBaseLanguage() +
           "; vFile: " + viewProvider.getVirtualFile() +
           "; copy.vFile: " + providerCopy.getVirtualFile() +
           "; fileType: " + viewProvider.getVirtualFile().getFileType() +
           "; copy.original(): " +
           (VirtualFileUtil.originalFile(providerCopy.getVirtualFile()));
  }

  private static @NotNull DiffLog replaceElementWithEvents(@NotNull ASTNode oldRoot, @NotNull ASTNode newRoot) {
    DiffLog diffLog = new DiffLog();
    if (oldRoot instanceof CompositeElement) {
      diffLog.appendReplaceElementWithEvents((CompositeElement)oldRoot, (CompositeElement)newRoot);
    }
    else {
      diffLog.nodeReplaced(oldRoot, newRoot);
    }
    return diffLog;
  }

  public static @NotNull DiffLog mergeTrees(@NotNull PsiFileImpl fileImpl,
                                            @NotNull ASTNode oldRoot,
                                            @NotNull ASTNode newRoot,
                                            @NotNull ProgressIndicator indicator,
                                            @NotNull CharSequence lastCommittedText) {
    PsiUtilCore.ensureValid(fileImpl);
    if (newRoot instanceof FileElement) {
      FileElement fileImplElement = fileImpl.getTreeElement();
      if (fileImplElement != null) {
        ((FileElement)newRoot).setCharTable(fileImplElement.getCharTable());
      }
    }

    try {
      newRoot.putUserData(TREE_TO_BE_REPARSED, Pair.create(oldRoot, lastCommittedText));
      if (isReplaceWholeNode(fileImpl, newRoot)) {  // maybe reparsed exception can be thrown here
        return replaceElementWithEvents(oldRoot, newRoot);
      }
      newRoot.getFirstChildNode();  // maybe reparsed in PsiBuilderImpl and have thrown exception here
    }
    catch (ReparsedSuccessfullyException e) {
      // reparsed in PsiBuilderImpl
      return e.getDiffLog();
    }
    finally {
      newRoot.putUserData(TREE_TO_BE_REPARSED, null);
    }

    List<CustomLanguageASTComparator> customLanguageASTComparators = CustomLanguageASTComparator.getMatchingComparators(fileImpl);
    ASTShallowComparator comparator = new ASTShallowComparator(indicator, customLanguageASTComparators);
    ASTStructure treeStructure = createInterruptibleASTStructure(newRoot, indicator);

    DiffLog diffLog = new DiffLog();
    diffTrees(oldRoot, diffLog, comparator, treeStructure, indicator, lastCommittedText);
    return diffLog;
  }

  public static <T> void diffTrees(@NotNull ASTNode oldRoot,
                                   @NotNull DiffTreeChangeBuilder<ASTNode, T> builder,
                                   @NotNull ShallowNodeComparator<ASTNode, T> comparator,
                                   @NotNull FlyweightCapableTreeStructure<T> newTreeStructure,
                                   @NotNull ProgressIndicator indicator,
                                   @NotNull CharSequence lastCommittedText) {
    ASTStructure oldTreeStructure = createInterruptibleASTStructure(oldRoot, indicator);
    CharSequence oldRootText = getOldRootText(oldRoot, oldTreeStructure, lastCommittedText, true);
    DiffTree.diff(oldTreeStructure, newTreeStructure, comparator, builder, oldRootText);
  }

  /**
   * Returns the text of {@code oldRoot} in {@code oldTreeStructure}, taken from {@code lastCommittedText}.
   * {@code lastCommittedText} is the text of the file.
   * When {@code mayBeRootText} is true, it can also be the text of the root, and a text of the same length as the root is that text.
   * For an {@link ASTChildRangeStructure}, the text of the root is the text of the children of its range.
   * {@link DiffTree} trusts this text and does not compare the leaf texts in a range that it knows is equal.
   * So this method checks the text against the old tree, and returns the text of the tree if they differ.
   * The check compares the lengths. In the unit test mode, except in a stress test, it also compares the chars.
   */
  static @NotNull CharSequence getOldRootText(@NotNull ASTNode oldRoot,
                                              @NotNull ASTStructure oldTreeStructure,
                                              @NotNull CharSequence lastCommittedText,
                                              boolean mayBeRootText) {
    int oldRootStart = oldTreeStructure.getStartOffset(oldRoot);
    int oldRootEnd = oldTreeStructure.getEndOffset(oldRoot);
    int oldRootLength = oldRootEnd - oldRootStart;
    CharSequence text = mayBeRootText && oldRootLength == lastCommittedText.length() ? lastCommittedText
                        : oldRootEnd <= lastCommittedText.length() ? lastCommittedText.subSequence(oldRootStart, oldRootEnd)
                        : null;
    if (text != null && (!isFullTextCheckEnabled() || StringUtil.equals(oldTreeStructure.toString(oldRoot), text))) {
      return text;
    }
    LOG.error("The last committed text does not match the old tree: old root " + oldRoot.getElementType() +
              " from " + oldRootStart + " to " + oldRootEnd + ", last committed text length " + lastCommittedText.length() +
              (text == null ? "" : ", the same length but other chars"));
    return oldTreeStructure.toString(oldRoot).toString();
  }

  private static boolean isFullTextCheckEnabled() {
    Application application = ApplicationManager.getApplication();
    return application != null && application.isUnitTestMode() && !ApplicationManagerEx.isInStressTest();
  }

  private static @NotNull ASTStructure createInterruptibleASTStructure(@NotNull ASTNode oldRoot, @NotNull ProgressIndicator indicator) {
    return new ASTStructure(oldRoot) {
      @Override
      public int getChildren(@NotNull ASTNode astNode, @NotNull Ref<ASTNode[]> into) {
        indicator.checkCanceled();
        return super.getChildren(astNode, into);
      }
    };
  }

  private static boolean isReplaceWholeNode(@NotNull PsiFileImpl fileImpl, @NotNull ASTNode newRoot) throws ReparsedSuccessfullyException {
    Boolean data = fileImpl.getUserData(DO_NOT_REPARSE_INCREMENTALLY);
    if (data != null) fileImpl.putUserData(DO_NOT_REPARSE_INCREMENTALLY, null);

    boolean explicitlyMarkedDeep = Boolean.TRUE.equals(data);

    if (explicitlyMarkedDeep || isTooDeep(fileImpl)) {
      return true;
    }

    ASTNode childNode = newRoot.getFirstChildNode();  // maybe reparsed in PsiBuilderImpl and have thrown exception here
    boolean childTooDeep = isTooDeep(childNode);
    if (childTooDeep) {
      childNode.putUserData(TREE_DEPTH_LIMIT_EXCEEDED, null);
      fileImpl.putUserData(TREE_DEPTH_LIMIT_EXCEEDED, Boolean.TRUE);
    }
    return childTooDeep;
  }

  /**
   * Returns {@code true} if no node of the file tree is deeper than {@link #INCREMENTAL_REPARSE_DEPTH_LIMIT}.
   * The walk does not parse a collapsed chameleon of the tree.
   * It makes a dry run instead: it parses a new chameleon with the same type and text, walks it and drops it.
   * The walk returns {@code false} at the first node deeper than the limit.
   * It also returns {@code false} for a collapsed root, and for a collapsed chameleon that it cannot create again.
   * <p>
   * A builder starts the depth at 0 in a chameleon that it parses alone.
   * The walk does the same only for a chameleon that it parses itself.
   * A parsed chameleon of the tree gives no restart, because an outer builder can make a lazy node and parse it inline.
   * So the walk can count a greater depth than the builders. This only keeps the mark.
   */
  @ApiStatus.Internal
  public static boolean isWithinDepthLimit(@NotNull FileElement fileElement) {
    return !TreeUtil.isCollapsedChameleon(fileElement) && isWithinDepthLimit(fileElement, true);
  }

  private static boolean isWithinDepthLimit(@NotNull ASTNode root, boolean live) {
    DepthLimitVisitor visitor = new DepthLimitVisitor(root, live);
    ((TreeElement)root).acceptTree(visitor);
    return !visitor.myTooDeep;
  }

  /**
   * Walks the tree without a recursion, so a deep tree cannot overflow the stack.
   * In the {@code live} tree, it makes a dry run of each collapsed chameleon and does not walk into it.
   * In a tree of a dry run, it parses each collapsed chameleon, because nothing else uses this tree.
   */
  private static final class DepthLimitVisitor extends RecursiveTreeElementWalkingVisitor {
    private final boolean myLive;
    /** The depth of the children of each node from the root to the current node. */
    private final IntArrayList myChildDepths = new IntArrayList();
    private boolean myTooDeep;

    DepthLimitVisitor(@NotNull ASTNode root, boolean live) {
      super(root, !live);
      myLive = live;
    }

    @Override
    protected void visitNode(TreeElement element) {
      ProgressManager.checkCanceled();
      boolean isRoot = myChildDepths.isEmpty();
      int depth = isRoot ? 0 : myChildDepths.topInt();
      boolean collapsed = TreeUtil.isCollapsedChameleon(element);
      myChildDepths.push(isRoot || collapsed ? 1 : depth + 1);
      // A builder counts a collapsed marker too, and a collapsed marker gives a leaf. So the walk checks each node.
      if (depth > INCREMENTAL_REPARSE_DEPTH_LIMIT) {
        stop();
      }
      else if (myLive && !isRoot && collapsed) {
        if (!isDryRunWithinDepthLimit(element)) {
          stop();
        }
      }
      else {
        super.visitNode(element);
      }
    }

    /** The walk calls it for each visited node, also for a node whose children it does not walk. */
    @Override
    protected void elementFinished(@NotNull ASTNode element) {
      myChildDepths.popInt();
    }

    private void stop() {
      myTooDeep = true;
      stopWalking();
    }
  }

  /**
   * Parses a new chameleon with the type and the text of the collapsed {@code chameleon}, as {@link #tryReparseNode} does.
   * The new chameleon goes into a {@link DummyHolder} with the PSI of {@code chameleon} as the context.
   * So the live chameleon stays collapsed.
   * Only a type that {@link IReparseableElementTypeBase#isReparseable} accepts for the text gets a dry run.
   */
  private static boolean isDryRunWithinDepthLimit(@NotNull ASTNode chameleon) {
    IElementType type = chameleon.getElementType();
    CharSequence text = chameleon.getChars();
    PsiFile file = SharedImplUtil.getContainingFile(chameleon);
    if (!(type instanceof IReparseableElementTypeBase) || file == null ||
        !((IReparseableElementTypeBase)type).isReparseable(chameleon, text, file.getViewProvider().getBaseLanguage(), file.getProject())) {
      return false;
    }
    CharTable charTable = SharedImplUtil.findCharTableByTree(chameleon);
    ASTNode copy;
    if (type instanceof ICustomParsingType) {
      copy = ((ICustomParsingType)type).parse(text, charTable);
    }
    else if (type instanceof ILazyParseableElementType) {
      copy = ((ILazyParseableElementType)type).createNode(text);
    }
    else {
      return false;
    }
    if (copy == null) {
      return false;
    }
    PsiElement context = chameleon.getPsi();
    InternalPsiVersioning.runModificationOfVersionedPsi(() -> {
      DummyHolder holder = DummyHolderFactory.createHolder(context.getManager(), null, context, charTable);
      holder.getTreeElement().rawAddChildren((TreeElement)copy);
      return null;
    });
    return isWithinDepthLimit(copy, false);
  }

  private static final class Reparser {
    private final @NotNull PsiFileImpl myFile;
    private final CharTable myCharTable;
    private final Language myBaseLanguage;

    private final @NotNull CharSequence myNewFileText;
    private final int myLengthShift;

    Reparser(@NotNull PsiFileImpl file, @NotNull FileASTNode oldFileNode, @NotNull CharSequence newFileText) {
      myLengthShift = newFileText.length() - oldFileNode.getTextLength();
      myBaseLanguage = file.getViewProvider().getBaseLanguage();
      myNewFileText = newFileText;
      myFile = file;
      myCharTable = oldFileNode.getCharTable();
    }

    /**
     * @return {@code null} means "try reparsing parent"
     *         {@link NodeReparse.Stop} means "reparsing failed, stop trying to reparse"
     *         other values mean "reparsing succeeded"
     */
    @Nullable NodeReparse reparseNode(@NotNull ASTNode node) {
      IElementType elementType = node.getElementType();
      if (!(elementType instanceof IReparseableElementTypeBase || elementType instanceof IReparseableLeafElementType)) {
        return null;
      }

      TextRange textRange = node.getTextRange();

      if (textRange.getLength() + myLengthShift <= 0 ||
          !myBaseLanguage.isKindOf(elementType.getLanguage()) &&
          !(elementType instanceof IReparseableLeafElementType) &&
          TreeUtil.containsOuterLanguageElements(node)) {
        return null;
      }

      int start = textRange.getStartOffset();
      int end = start + textRange.getLength() + myLengthShift;
      if (end > myNewFileText.length()) {
        reportInconsistentLength(myFile, myNewFileText, node, start, end);
        return NodeReparse.Stop.INSTANCE;
      }

      CharSequence newTextStr = myNewFileText.subSequence(start, end);

      ASTNode newNode;
      if (elementType instanceof IReparseableElementTypeBase) {
        newNode =
          tryReparseNode((IReparseableElementTypeBase)elementType, node, newTextStr, myFile.getManager(), myBaseLanguage, myCharTable);
      }
      else {
        assert elementType instanceof IReparseableLeafElementType;
        // The new text can be a view of the whole document text. A new leaf that keeps the view keeps the document text reachable.
        newNode = tryReparseLeaf((IReparseableLeafElementType<?>)elementType, node, newTextStr.toString());
      }

      if (newNode == null) {
        return null;
      }

      if (newNode.getTextLength() != newTextStr.length()) {
        String details = ApplicationManager.getApplication().isInternal()
                         ? "text=" + newTextStr + "; treeText=" + newNode.getText() + ";"
                         : "";
        LOG.error("Inconsistent reparse: " + details + " type=" + elementType);
      }

      return new NodeReparse.Replaced(node, newNode);
    }
  }
}
